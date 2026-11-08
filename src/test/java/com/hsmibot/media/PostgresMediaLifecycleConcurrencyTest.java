package com.hsmibot.media;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.Assumptions;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;
import com.hsmibot.media.service.MediaUploadFinalizer;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.LocalMediaStorage;
import com.hsmibot.media.service.MediaUploadAdmission;
import com.hsmibot.media.service.MediaUploadRecovery;
import com.hsmibot.media.repository.MediaStorageOperationTransitions;
import com.hsmibot.media.api.MediaUploadStatusRequest;
import com.hsmibot.media.entity.Media;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Arrays;
import java.util.UUID;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.JdbcTemplate;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Same real-service concurrency fixture against the explicitly isolated local PostgreSQL cluster. */
@EnabledIfEnvironmentVariable(named = "ISOLATED_SCHEMA_TEST_URL", matches = "jdbc:postgresql://(127\\.0\\.0\\.1|host\\.docker\\.internal):[0-9]+/flyway_full_test")
class PostgresMediaLifecycleConcurrencyTest extends MediaRetentionIntegrationTest {
    @Autowired MediaUploadFinalizer finalizer;
    @Autowired JdbcTemplate jdbc;
    @Autowired MediaUploadAdmission uploadAdmission;
    @Autowired MediaStorageOperationTransitions operationTransitions;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;
    @DynamicPropertySource static void postgres(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.datasource.username", () -> "lab");
        properties.add("spring.datasource.password", () -> {
            String password = System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
            if (password == null || password.isBlank()) {
                throw new IllegalStateException("ISOLATED_SCHEMA_TEST_PASSWORD is missing in test JVM");
            }
            return password;
        });
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.flyway.url", () -> System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.flyway.user", () -> "lab");
        properties.add("spring.flyway.password", () -> {
            String password = System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
            if (password == null || password.isBlank()) {
                throw new IllegalStateException("ISOLATED_SCHEMA_TEST_PASSWORD is missing in test JVM");
            }
            return password;
        });
    }

    @Test void jpaLockAndFlushExposePostgresLocksAndRollback() throws Exception {
        long id=capture();String original=row(id).getUploadError();
        var locked=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newSingleThreadExecutor();
        try {
            var holder=pool.submit(()->new TransactionTemplate(manager).execute(tx->{
                var entity=media.lockById(id).orElseThrow();
                var modes=jdbc.queryForList("select mode from pg_locks where pid=pg_backend_pid() and relation='media'::regclass and granted",String.class);
                assertThat(modes).contains("RowShareLock");
                entity.setUploadError("flush-probe");
                assertThat(jdbc.queryForObject("select upload_error from media where media_id=?",String.class,id)).isEqualTo(original);
                entityManager.flush();
                assertThat(jdbc.queryForObject("select upload_error from media where media_id=?",String.class,id)).isEqualTo("flush-probe");
                var after=jdbc.queryForList("select mode from pg_locks where pid=pg_backend_pid() and relation='media'::regclass and granted",String.class);
                assertThat(after).contains("RowExclusiveLock");
                locked.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                tx.setRollbackOnly();return true;
            }));
            assertThat(locked.await(10,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->
                    jdbc.queryForObject("select media_id from media where media_id=? for update nowait",Long.class,id)))
                    .satisfies(e->assertThat(sqlState(e)).isEqualTo("55P03"));
            release.countDown();assertThat(holder.get(10,TimeUnit.SECONDS)).isTrue();
            assertThat(row(id).getUploadError()).isEqualTo(original);
        }finally{release.countDown();pool.shutdownNow();}
    }

    private static String sqlState(Throwable error){
        for(Throwable e=error;e!=null;e=e.getCause())if(e instanceof java.sql.SQLException sql)return sql.getSQLState();
        return null;
    }

    @Test void postgresUploadAndDownloadUseLinuxFilesystemAndQuotaIsIdempotent(@TempDir Path temp) throws Exception {
        assertThat(System.getProperty("os.name").toLowerCase()).contains("linux");
        long seed=capture();
        long mediaId=pendingSibling(seed);
        LocalMediaStorage local=attachLocalStorage(temp.resolve("media"));
        try {
            long publishedBefore=quota("published_bytes");
            long reservedBefore=quota("reserved_bytes");
            upload(mediaId,3000);
            Media stored=row(mediaId);
            var canonical=local.inspect(stored.getObjectKey(),"image/jpeg");
            assertThat(canonical.size()).isEqualTo(3000);
            assertThat(canonical.sha256()).isEqualTo(sha256(new byte[3000]));
            long objectDevice=((Number)Files.getAttribute(temp.resolve("media/objects"),"unix:dev")).longValue();
            long stagingDevice=((Number)Files.getAttribute(temp.resolve("media/.staging"),"unix:dev")).longValue();
            assertThat(stagingDevice).isEqualTo(objectDevice);
            assertThat(Files.getFileStore(temp.resolve("media")).type()).isNotBlank();
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+3000);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);

            var response=mvc.perform(get("/api/media/{id}/content",mediaId)
                    .with(jwt().jwt(j->j.subject(owner.toString()))))
                .andExpect(status().isOk()).andReturn().getResponse();
            assertThat(response.getContentAsByteArray()).containsExactly(new byte[3000]);

            upload(mediaId,3000);
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+3000);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);

            mediaService.delete(owner,mediaId);
            assertThat(local.exists(stored.getObjectKey())).isFalse();
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("DELETED");
            assertThat(jdbc.queryForObject("""
                    select status from media_storage_operation
                    where media_id=? and operation_type='DELETE'
                    """,String.class,mediaId)).isEqualTo("FINALIZED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            mediaService.delete(owner,mediaId);
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
        } finally {
            closeLocalStorage(local);
        }
    }

    @Test void postgresUploadDownloadRetentionAndRecoveryUseCanonicalFilesystemObject(@TempDir Path temp) throws Exception {
        assertThat(System.getProperty("os.name").toLowerCase()).contains("linux");
        LocalMediaStorage local=attachLocalStorage(temp.resolve("media"));
        try {
            var evidence=evidence(true);
            Media stored=row(evidence.media());
            var canonical=local.inspect(stored.getObjectKey(),stored.getMimeType());
            assertThat(canonical.size()).isEqualTo(2000);
            assertThat(canonical.sha256()).isEqualTo(sha256(new byte[2000]));
            long publishedBefore=quota("published_bytes");
            long reservedBefore=quota("reserved_bytes");

            var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                    "http://localhost:"+serverPort+"/api/media/"+evidence.media()+"/content"))
                    .header("Authorization","Bearer "+accessToken(owner)).GET().build();
            var response=java.net.http.HttpClient.newHttpClient().send(request,
                    java.net.http.HttpResponse.BodyHandlers.ofByteArray());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).containsExactly(new byte[2000]);

            var report=cleanup.run(days(8),false);

            assertThat(report.deleted()).isEqualTo(1);
            recoverUploads();
            recoverUploads();
            assertThat(local.exists(stored.getObjectKey())).isFalse();
            assertThat(row(evidence.media()).getUploadStatus()).isEqualTo("DELETED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore-2000);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            cleanup.run(days(8),false);
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore-2000);
        } finally {
            closeLocalStorage(local);
        }
    }

    @Test void postgresRecoveryRepairsUploadCrashBoundariesWithoutDoubleChargingQuota(@TempDir Path temp) throws Exception {
        assertThat(System.getProperty("os.name").toLowerCase()).contains("linux");
        long seed=capture();
        LocalMediaStorage local=attachLocalStorage(temp.resolve("media"));
        try {
            recoverUploads();
            long publishedBefore=quota("published_bytes");
            long reservedBefore=quota("reserved_bytes");
            long receivingMedia=pendingSibling(seed);
            var receiving=uploadAdmission.admit(robot,receivingMedia);
            restartStorage(local,temp.resolve("media"));
            local=attachLocalStorage(temp.resolve("media"));
            recoverUploads();
            assertOperation(receiving.operationId(),"ABORTED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);

            byte[] bytes=new byte[3000];
            long preparedMedia=pendingSibling(seed);
            var prepared=prepareUpload(local,preparedMedia,bytes);
            restartStorage(local,temp.resolve("media"));
            local=attachLocalStorage(temp.resolve("media"));
            recoverUploads();
            assertOperation(prepared.operationId(),"FINALIZED");
            assertThat(local.exists(prepared.objectKey())).isTrue();
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+3000);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);

            long publishedMedia=pendingSibling(seed);
            var published=prepareUpload(local,publishedMedia,bytes);
            var staged=local.inspectStaging(published.stagingToken().toString());
            local.publish(published.objectKey(),"image/jpeg",staged);
            restartStorage(local,temp.resolve("media"));
            local=attachLocalStorage(temp.resolve("media"));
            recoverUploads();
            assertOperation(published.operationId(),"FINALIZED");
            assertThat(local.exists(published.objectKey())).isTrue();
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+6000);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);

            long finalizedMedia=pendingSibling(seed);
            var finalized=prepareUpload(local,finalizedMedia,bytes);
            var finalizedStage=local.inspectStaging(finalized.stagingToken().toString());
            local.publish(finalized.objectKey(),"image/jpeg",finalizedStage);
            assertThat(finalizer.finalizePublished(finalizedMedia,finalized.operationId(),finalized.generation(),
                    finalized.attemptToken(),new MediaStorage.StoredObject(finalized.objectKey(),"image/jpeg",
                            finalizedStage.size(),finalizedStage.sha256()),LocalDateTime.now(ZoneOffset.UTC))).isTrue();
            assertThat(Files.exists(temp.resolve("media/.staging")
                    .resolve(finalized.stagingToken()+".part"))).isTrue();
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+9000);
            assertThat(quota("reserved_bytes")).isGreaterThan(reservedBefore);

            restartStorage(local,temp.resolve("media"));
            local=attachLocalStorage(temp.resolve("media"));
            recoverUploads();
            recoverUploads();
            assertOperation(finalized.operationId(),"FINALIZED");
            assertThat(Files.exists(temp.resolve("media/.staging")
                    .resolve(finalized.stagingToken()+".part"))).isFalse();
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+9000);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);

            for(boolean unlinkBeforeRecovery:List.of(false,true)) {
                long deletingMedia=pendingSibling(seed);
                upload(deletingMedia,3000);
                var deletingRow=row(deletingMedia);
                UUID deleteOperation=prepareDeleteRecord(deletingMedia,local);
                if(unlinkBeforeRecovery)local.delete(deletingRow.getObjectKey());
                restartStorage(local,temp.resolve("media"));
                local=attachLocalStorage(temp.resolve("media"));
                recoverUploads();
                recoverUploads();
                assertOperation(deleteOperation,"FINALIZED");
                assertThat(row(deletingMedia).getUploadStatus()).isEqualTo("DELETED");
                assertThat(local.exists(deletingRow.getObjectKey())).isFalse();
                assertThat(quota("published_bytes")).isEqualTo(publishedBefore+9000);
                assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            }
        } finally {
            closeLocalStorage(local);
        }
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="MEDIA_ENOSPC_TEST_ROOT",matches="/.+")
    void httpUploadDiskFullReleasesQuotaAndRetryDeletesOnce() throws Exception {
        Path mount=Path.of(System.getenv("MEDIA_ENOSPC_TEST_ROOT")).toRealPath();
        assertThat(Files.getFileStore(mount).type()).isEqualTo("ext4");
        assertThat(Files.getFileStore(mount).getTotalSpace()).isLessThan(128L*1024*1024);
        long seed=capture(),mediaId=pendingSibling(seed);
        Path root=mount.resolve("http-media-"+UUID.randomUUID()),filler=mount.resolve("http-filler-"+UUID.randomUUID());
        LocalMediaStorage local=attachLocalStorage(root);
        try {
            long publishedBefore=quota("published_bytes"),reservedBefore=quota("reserved_bytes");
            var diskFailure=new AtomicReference<IOException>();var first=new java.util.concurrent.atomic.AtomicBoolean(true);
            doAnswer(call->{
                java.io.InputStream original=call.getArgument(1);
                var input=new java.io.FilterInputStream(original){
                    @Override public int read(byte[] b,int off,int len) throws IOException {
                        if(first.compareAndSet(true,false)) {
                            try(var out=Files.newOutputStream(filler,java.nio.file.StandardOpenOption.CREATE_NEW,java.nio.file.StandardOpenOption.WRITE)){
                                byte[] block=new byte[65536];while(true)out.write(block);
                            }catch(IOException failure){diskFailure.set(failure);}
                        }
                        return super.read(b,off,len);
                    }
                };
                return local.stage(call.getArgument(0),input,call.getArgument(2));
            }).when(storage).stage(anyString(),any(),anyLong());
            byte[] bytes=new byte[65536];String boundary="enospc-http-boundary";
            var body=new java.io.ByteArrayOutputStream();
            body.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"capture.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            body.write(bytes);body.write(("\r\n--"+boundary+"--\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:"+serverPort+"/api/gateway/robots/"+robot+"/media/"+mediaId+"/upload"))
                    .header("X-Robot-Gateway-Key","retention-test-key").header("Content-Type","multipart/form-data; boundary="+boundary)
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
            var client=java.net.http.HttpClient.newHttpClient();
            var failed=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(diskFailure.get()).isNotNull().hasMessageContaining("No space left on device");
            assertThat(failed.statusCode()).as(failed.body()).isEqualTo(502);
            assertThat(json.readTree(failed.body()).path("code").asText()).isEqualTo("MEDIA_STORAGE_UPLOAD_FAILED");
            assertThat(row(mediaId).getUploadStatus()).isNotEqualTo("AVAILABLE");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            Files.delete(filler);
            recoverUploads();recoverUploads();
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            try(var entries=Files.list(root.resolve(".staging"))){assertThat(entries).isEmpty();}
            var retried=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(retried.statusCode()).as(retried.body()).isEqualTo(200);
            assertThat(json.readTree(retried.body()).path("data").path("id").asLong()).isEqualTo(mediaId);
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("AVAILABLE");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+bytes.length);
            mediaService.delete(owner,mediaId);mediaService.delete(owner,mediaId);recoverUploads();
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("DELETED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
        } finally {Files.deleteIfExists(filler);closeLocalStorage(local);}
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="MEDIA_ENOSPC_TEST_ROOT",matches="/.+")
    void realExt4FullRecoveryReleasesQuotaAndAllowsRetry() throws Exception {
        Path mount=Path.of(System.getenv("MEDIA_ENOSPC_TEST_ROOT")).toRealPath();
        assertThat(Files.getFileStore(mount).type()).isEqualTo("ext4");
        assertThat(Files.getFileStore(mount).getTotalSpace()).isLessThan(128L*1024*1024);
        long seed=capture(), mediaId=pendingSibling(seed);
        Path root=mount.resolve("media-"+UUID.randomUUID()), filler=mount.resolve("filler-"+UUID.randomUUID());
        LocalMediaStorage local=attachLocalStorage(root);
        try {
            long publishedBefore=quota("published_bytes"),reservedBefore=quota("reserved_bytes");
            var attempt=uploadAdmission.admit(robot,mediaId);
            var diskFailure=new java.util.concurrent.atomic.AtomicReference<java.io.IOException>();
            var input=new java.io.InputStream() {
                boolean first=true;
                @Override public int read(){throw new UnsupportedOperationException();}
                @Override public int read(byte[] buffer,int offset,int length) throws java.io.IOException {
                    if(!first)return -1;first=false;
                    try(var out=Files.newOutputStream(filler,java.nio.file.StandardOpenOption.CREATE_NEW,java.nio.file.StandardOpenOption.WRITE)) {
                        byte[] block=new byte[65536];while(true)out.write(block);
                    } catch(java.io.IOException failure) {diskFailure.set(failure);}
                    java.util.Arrays.fill(buffer,offset,offset+length,(byte)7);return length;
                }
            };
            assertThatThrownBy(()->local.stage(attempt.stagingToken().toString(),input,65536))
                    .isInstanceOf(java.io.IOException.class).hasMessageContaining("No space left on device");
            assertThat(diskFailure.get()).isNotNull().hasMessageContaining("No space left on device");
            assertOperation(attempt.operationId(),"RECEIVING");
            assertThat(row(mediaId).getUploadStatus()).isNotEqualTo("AVAILABLE");
            assertThat(local.exists(attempt.objectKey())).isFalse();
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isGreaterThan(reservedBefore);
            Files.delete(filler);
            recoverUploads();recoverUploads();
            assertOperation(attempt.operationId(),"ABORTED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            assertThat(Files.exists(root.resolve(".staging").resolve(attempt.stagingToken()+".part"))).isFalse();
            upload(mediaId,3000);
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("AVAILABLE");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+3000);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            assertThat(local.inspect(row(mediaId).getObjectKey(),"image/jpeg").size()).isEqualTo(3000);
        } finally {Files.deleteIfExists(filler);closeLocalStorage(local);}
    }

    @Test void retentionDeleteFailureRetriesAndRestartNeverReleasesQuotaTwice(@TempDir Path temp) throws Exception {
        Path root=temp.resolve("retention-retry");
        LocalMediaStorage local=attachLocalStorage(root);
        try {
            long initial=quota("published_bytes"),reserved=quota("reserved_bytes");
            var evidence=evidence(true);long mediaId=evidence.media();
            String key=row(mediaId).getObjectKey();
            assertThat(quota("published_bytes")).isEqualTo(initial+2000);
            var calls=new java.util.concurrent.atomic.AtomicInteger();
            doAnswer(call->{if(calls.getAndIncrement()==0)throw new IOException("injected delete failure");local.delete(call.getArgument(0));return null;}).when(storage).delete(key);
            var failed=cleanup.run(days(8),false);
            assertThat(failed.failed()).isEqualTo(1);assertThat(row(mediaId).getUploadStatus()).isEqualTo("AVAILABLE");
            assertThat(local.exists(key)).isTrue();assertThat(quota("published_bytes")).isEqualTo(initial+2000);
            assertThat(jdbc.queryForObject("select status from media_storage_operation where media_id=? and operation_type='DELETE'",String.class,mediaId)).isEqualTo("DELETE_PREPARED");
            assertThat(cleanup.run(days(8),false).deleted()).isEqualTo(1);
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("DELETED");assertThat(local.exists(key)).isFalse();
            assertThat(quota("published_bytes")).isEqualTo(initial);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and operation_type='DELETE' and status='FINALIZED' and accounting_status='APPLIED'",Long.class,mediaId)).isEqualTo(1);
        } finally {closeLocalStorage(local);}
        LocalMediaStorage resumed=attachLocalStorage(root);
        try {long published=quota("published_bytes"),reserved=quota("reserved_bytes");recoverUploads();recoverUploads();
            assertThat(quota("published_bytes")).isEqualTo(published);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
        } finally {closeLocalStorage(resumed);}
    }

    @Test void deleteFinalizeRollbackRetainsQuotaUntilRecoveryCommitsExactlyOnce(@TempDir Path temp) throws Exception {
        assertThat(System.getProperty("os.name").toLowerCase()).contains("linux");
        long seed=capture();
        LocalMediaStorage local=attachLocalStorage(temp.resolve("media"));
        try {
            long mediaId=pendingSibling(seed);
            upload(mediaId,3000);
            Media stored=row(mediaId);
            long publishedBefore=quota("published_bytes");
            long reservedBefore=quota("reserved_bytes");
            UUID operation=prepareDeleteRecord(mediaId,local);
            var ledger=jdbc.queryForMap("""
                    select generation,attempt_token from media_storage_operation where operation_id=?
                    """,operation);
            var deleteEvidence=local.inspectForDelete(stored.getObjectKey(),stored.getMimeType());
            local.delete(stored.getObjectKey());

            boolean attempted=operationLock.withLock(mediaId,()->new TransactionTemplate(manager).execute(tx->{
                boolean finalized=operationTransitions.finalizeDelete(mediaId,operation,
                        ((Number)ledger.get("generation")).longValue(),
                        (UUID)ledger.get("attempt_token"),deleteEvidence,LocalDateTime.now(ZoneOffset.UTC));
                tx.setRollbackOnly();
                return finalized;
            }));

            assertThat(attempted).isTrue();
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("AVAILABLE");
            assertOperation(operation,"DELETE_PREPARED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            assertThat(local.exists(stored.getObjectKey())).isFalse();

            recoverUploads();
            recoverUploads();

            assertThat(row(mediaId).getUploadStatus()).isEqualTo("DELETED");
            assertOperation(operation,"FINALIZED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore-3000);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
        } finally {
            closeLocalStorage(local);
        }
    }

    @Test void forciblyKilledBackendProcessesRecoverUploadBoundariesFromPostgresAndExt4(@TempDir Path temp)
            throws Exception {
        assertThat(System.getProperty("os.name").toLowerCase()).contains("linux");
        Assumptions.assumeTrue("ext4".equalsIgnoreCase(Files.getFileStore(temp).type()),
                "Run this process-crash test with java.io.tmpdir on ext4");
        String databasePassword=System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
        assertThat(databasePassword).isNotBlank();
        long seed=capture();
        Path root=temp.resolve("backend-media");
        Path bin=Path.of(System.getProperty("java.home"),"bin","java");
        String classpath=System.getProperty("surefire.test.class.path");
        assertThat(classpath).as("Surefire test classpath for the child Backend JVM").isNotBlank();

        List<String> boundaries=Arrays.stream(System.getProperty("media.crash.boundaries",
                "RECEIVING,PREPARED,PUBLISHED,BEFORE_FINALIZE,AFTER_FINALIZE").split(",")).toList();
        for(String boundary:boundaries) {
            long mediaId=pendingSibling(seed);
            long publishedBefore=quota("published_bytes");
            long reservedBefore=quota("reserved_bytes");
            Path marker=temp.resolve("backend-"+boundary+".ready");
            Path log=temp.resolve("backend-"+boundary+".log");
            Process backend=startBackendProcess(bin,classpath,databasePassword,root,marker,log,boundary,robot,mediaId);
            try {
                awaitBackendMarker(backend,marker,log);
                var operation=jdbc.queryForMap("""
                        select operation_id,generation,status,object_key,staging_token
                        from media_storage_operation where media_id=? and operation_type='UPLOAD'
                        order by generation desc limit 1
                        """,mediaId);
                UUID operationId=(UUID)operation.get("operation_id");
                String key=(String)operation.get("object_key");
                UUID staging=(UUID)operation.get("staging_token");
                boolean published=List.of("PUBLISHED","BEFORE_FINALIZE","AFTER_FINALIZE").contains(boundary);
                boolean finalized="AFTER_FINALIZE".equals(boundary);
                assertThat(operation.get("status")).isEqualTo(finalized?"FINALIZED":published?"PREPARED":
                        "RECEIVING".equals(boundary)?"RECEIVING":"PREPARED");
                assertThat(Files.exists(root.resolve(".staging").resolve(staging+".part")))
                        .isEqualTo(!"RECEIVING".equals(boundary));
                assertThat(Files.exists(root.resolve("objects").resolve(key))).isEqualTo(published);

                backend.destroyForcibly();
                assertThat(backend.waitFor(20,TimeUnit.SECONDS)).isTrue();
            } finally {
                if(backend.isAlive())backend.destroyForcibly().waitFor(20,TimeUnit.SECONDS);
            }

            Path recoveryMarker=temp.resolve("recovery-"+boundary+".ready");
            Process restarted=startBackendProcess(bin,classpath,databasePassword,root,recoveryMarker,
                    temp.resolve("recovery-"+boundary+".log"),"RECOVER",0,0);
            try {
                awaitBackendMarker(restarted,recoveryMarker,temp.resolve("recovery-"+boundary+".log"));
                var operation=jdbc.queryForMap("""
                        select operation_id,status,accounting_status,staging_token,object_key,expected_size
                        from media_storage_operation where media_id=? and operation_type='UPLOAD'
                        order by generation desc limit 1
                        """,mediaId);
                boolean receiving="RECEIVING".equals(boundary);
                if(receiving) {
                    assertThat(operation.get("status")).isEqualTo("ABORTED");
                    assertThat(operation.get("accounting_status")).isEqualTo("PENDING");
                    assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
                    assertThat(row(mediaId).getUploadStatus()).isNotEqualTo("AVAILABLE");
                } else {
                    assertThat(operation.get("status")).isEqualTo("FINALIZED");
                    assertThat(operation.get("accounting_status")).isEqualTo("APPLIED");
                    assertThat(row(mediaId).getUploadStatus()).isEqualTo("AVAILABLE");
                    assertThat(quota("published_bytes")).isEqualTo(publishedBefore+3000);
                    assertThat(Files.exists(root.resolve("objects").resolve((String)operation.get("object_key")))).isTrue();
                }
                assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
                assertThat(Files.exists(root.resolve(".staging").resolve(operation.get("staging_token")+".part"))).isFalse();
                restarted.destroyForcibly();
                assertThat(restarted.waitFor(20,TimeUnit.SECONDS)).isTrue();
            } finally {
                if(restarted.isAlive())restarted.destroyForcibly().waitFor(20,TimeUnit.SECONDS);
            }
        }
    }

    @Test void realBackendHttpUploadDownloadDeleteAndRestartPreserveMediaContract(@TempDir Path temp)
            throws Exception {
        assertThat(System.getProperty("os.name").toLowerCase()).contains("linux");
        Assumptions.assumeTrue("ext4".equalsIgnoreCase(Files.getFileStore(temp).type()),
                "Run this process test with java.io.tmpdir on ext4");
        String databasePassword=System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
        assertThat(databasePassword).isNotBlank();
        long seed=capture();
        long mediaId=pendingSibling(seed);
        Path root=temp.resolve("http-backend-media");
        Path bin=Path.of(System.getProperty("java.home"),"bin","java");
        String classpath=System.getProperty("surefire.test.class.path");
        assertThat(classpath).as("Surefire test classpath for the child Backend JVM").isNotBlank();
        int port;
        try(var socket=new java.net.ServerSocket(0)) { port=socket.getLocalPort(); }

        byte[] content=new byte[3*1024*1024];
        new java.util.Random(47).nextBytes(content);
        String expectedSha=sha256(content);
        long publishedBefore=quota("published_bytes");
        long reservedBefore=quota("reserved_bytes");
        Path serverMarker=temp.resolve("http-backend.ready");
        Path serverLog=temp.resolve("http-backend.log");
        Process backend=startBackendProcess(bin,classpath,databasePassword,root,serverMarker,serverLog,
                "SERVE",robot,mediaId,port,true);
        try {
            awaitBackendMarker(backend,serverMarker,serverLog);
            var client=java.net.http.HttpClient.newHttpClient();
            var upload=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:"+port+
                            "/api/gateway/robots/"+robot+"/media/"+mediaId+"/upload"))
                    .header("X-Robot-Gateway-Key","retention-test-key")
                    .header("Content-Type","multipart/form-data; boundary=media-e2e-boundary")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(multipart(content,"media-e2e-boundary")))
                    .build();
            var uploaded=client.send(upload,java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(uploaded.statusCode()).isEqualTo(200);
            var payload=json.readTree(uploaded.body()).path("data");
            assertThat(payload.path("id").asLong()).isEqualTo(mediaId);
            assertThat(payload.path("uploadStatus").asText()).isEqualTo("AVAILABLE");
            assertThat(payload.path("mimeType").asText()).isEqualTo("image/jpeg");
            assertThat(payload.path("fileSize").asLong()).isEqualTo(content.length);
            assertThat(payload.path("sha256").asText()).isEqualTo(expectedSha);
            assertThat(jdbc.queryForObject("select storage_sha256 from media where media_id=?",
                    String.class,mediaId)).isEqualTo(expectedSha);
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+content.length);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);

            var download=java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                            "http://localhost:"+port+"/api/media/"+mediaId+"/content"))
                    .header("Authorization","Bearer "+accessToken(owner)).GET().build();
            var downloaded=client.send(download,java.net.http.HttpResponse.BodyHandlers.ofInputStream());
            assertThat(downloaded.statusCode()).isEqualTo(200);
            assertThat(downloaded.headers().firstValueAsLong("Content-Length")).hasValue(content.length);
            var digest=java.security.MessageDigest.getInstance("SHA-256");
            long downloadedBytes=0;
            try(var stream=downloaded.body()) {
                byte[] buffer=new byte[64*1024];
                for(int count;(count=stream.read(buffer))!=-1;) {
                    digest.update(buffer,0,count);
                    downloadedBytes+=count;
                }
            }
            assertThat(downloadedBytes).isEqualTo(content.length);
            assertThat(java.util.HexFormat.of().formatHex(digest.digest())).isEqualTo(expectedSha);

            String objectKey=payload.path("objectKey").asText();
            var delete=java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                            "http://localhost:"+port+"/api/media/"+mediaId))
                    .header("Authorization","Bearer "+accessToken(owner))
                    .DELETE().build();
            var deleted=client.send(delete,java.net.http.HttpResponse.BodyHandlers.discarding());
            assertThat(deleted.statusCode()).isEqualTo(204);
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("DELETED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            assertThat(Files.exists(root.resolve("objects").resolve(objectKey))).isFalse();
        } finally {
            stopBackendProcess(backend);
        }

        Path recoveryMarker=temp.resolve("http-recovery.ready");
        Process restarted=startBackendProcess(bin,classpath,databasePassword,root,recoveryMarker,
                temp.resolve("http-recovery.log"),"RECOVER",0,0,0,false);
        try {
            awaitBackendMarker(restarted,recoveryMarker,temp.resolve("http-recovery.log"));
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("DELETED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            var deleteOperation=jdbc.queryForMap("""
                    select status,accounting_status,expected_sha256,expected_size
                    from media_storage_operation where media_id=? and operation_type='DELETE'
                    order by generation desc limit 1
                    """,mediaId);
            assertThat(deleteOperation.get("status")).isEqualTo("FINALIZED");
            assertThat(deleteOperation.get("accounting_status")).isEqualTo("APPLIED");
            assertThat(((Number)deleteOperation.get("expected_size")).longValue()).isEqualTo(content.length);
            assertThat(deleteOperation.get("expected_sha256")).isEqualTo(expectedSha);
            assertThat(Files.exists(root.resolve("objects").resolve(row(mediaId).getObjectKey()))).isFalse();
        } finally {
            stopBackendProcess(restarted);
        }
    }

    private Process startBackendProcess(Path javaExecutable,String classpath,String databasePassword,Path root,Path marker,
                                        Path log,String mode,long robotId,long mediaId) throws IOException {
        return startBackendProcess(javaExecutable,classpath,databasePassword,root,marker,log,mode,robotId,mediaId,0,false);
    }

    private Process startBackendProcess(Path javaExecutable,String classpath,String databasePassword,Path root,Path marker,
                                        Path log,String mode,long robotId,long mediaId,int port,boolean web) throws IOException {
        var command=new java.util.ArrayList<String>();
        command.add(javaExecutable.toString());
        command.add("-cp");
        command.add(classpath);
        command.add(MediaCrashBoundaryWorker.class.getName());
        command.add("--spring.profiles.active=test");
        if(!web)command.add("--spring.main.web-application-type=none");
        else command.add("--server.port="+port);
        command.add("--spring.main.banner-mode=off");
        command.add("--spring.datasource.url="+System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        command.add("--spring.datasource.username=lab");
        command.add("--spring.datasource.driver-class-name=org.postgresql.Driver");
        command.add("--spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect");
        command.add("--spring.jpa.hibernate.ddl-auto=validate");
        command.add("--spring.flyway.enabled=false");
        command.add("--app.media.local.root="+root);
        command.add("--app.media.min-free-bytes=0");
        command.add("--app.media.require-mount=false");
        command.add("--app.media.retention.enabled=false");
        command.add("--app.robot.gateway.shared-secret=retention-test-key");
        command.add("--app.robot.mqtt.enabled=false");
        command.add("--app.schedule.enabled=false");
        command.add("--app.face.analysis.enabled=false");
        command.add("--app.mapping.cleanup-enabled=false");
        command.add("--app.workflow.recovery-enabled=false");
        command.add("--worker.mode="+mode);
        command.add("--worker.robot-id="+robotId);
        command.add("--worker.media-id="+mediaId);
        command.add("--worker.marker="+marker);
        Files.createDirectories(root);
        var builder=new ProcessBuilder(command).directory(root.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("SPRING_DATASOURCE_PASSWORD",databasePassword);
        builder.environment().put("SPRING_FLYWAY_PASSWORD",databasePassword);
        return builder.start();
    }

    private static byte[] multipart(byte[] content,String boundary) {
        byte[] prefix=("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"capture.jpg\"\r\n"+
                "Content-Type: image/jpeg\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] suffix=("\r\n--"+boundary+"--\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] body=Arrays.copyOf(prefix,prefix.length+content.length+suffix.length);
        System.arraycopy(content,0,body,prefix.length,content.length);
        System.arraycopy(suffix,0,body,prefix.length+content.length,suffix.length);
        return body;
    }

    private static void stopBackendProcess(Process backend) throws InterruptedException {
        if(!backend.isAlive())return;
        backend.destroy();
        if(!backend.waitFor(20,TimeUnit.SECONDS)) {
            backend.destroyForcibly();
            assertThat(backend.waitFor(20,TimeUnit.SECONDS)).isTrue();
        }
    }

    private void awaitBackendMarker(Process backend,Path marker,Path log) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(240);
        while(!Files.exists(marker)&&System.nanoTime()<deadline) {
            if(!backend.isAlive())
                throw new AssertionError("Backend process exited before its marker: "+Files.readString(log));
            Thread.sleep(25);
        }
        assertThat(Files.exists(marker)).as("Backend process reached its requested boundary; log: "+Files.readString(log))
                .isTrue();
    }

    private long pendingSibling(long sourceId) {
        return new TransactionTemplate(manager).execute(tx->{
            Media source=media.findById(sourceId).orElseThrow();
            Media pending=new Media();
            pending.setMissionEvent(source.getMissionEvent());
            pending.setMediaType("IMAGE");
            pending.setFileName("pending.jpg");
            pending.setMimeType("image/jpeg");
            pending.setFileSize(3000L);
            pending.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
            pending.setMediaSource("USER_REQUEST");
            pending.setUploadStatus("PENDING");
            pending.setUploadAttempt(0);
            return media.saveAndFlush(pending).getMediaId();
        });
    }

    private LocalMediaStorage attachLocalStorage(Path root) throws Exception {
        var local=new LocalMediaStorage(root.toString(),"",26214400,5368709120L,0,false,3,"LOCAL_VPS");
        ReflectionTestUtils.invokeMethod(local,"initialize");
        reset(storage);
        when(storage.store(anyString(),anyString(),any(),anyLong())).thenAnswer(c->
                local.store(c.getArgument(0),c.getArgument(1),c.getArgument(2),c.getArgument(3)));
        when(storage.open(anyString())).thenAnswer(c->local.open(c.getArgument(0)));
        when(storage.exists(anyString())).thenAnswer(c->local.exists(c.getArgument(0)));
        doAnswer(c->{local.delete(c.getArgument(0));return null;}).when(storage).delete(anyString());
        when(storage.stage(anyString(),any(),anyLong())).thenAnswer(c->
                local.stage(c.getArgument(0),c.getArgument(1),c.getArgument(2)));
        when(storage.publish(anyString(),anyString(),any())).thenAnswer(c->
                local.publish(c.getArgument(0),c.getArgument(1),c.getArgument(2)));
        doAnswer(c->{local.cleanup(c.getArgument(0));return null;}).when(storage).cleanup(anyString());
        when(storage.inspectStaging(anyString())).thenAnswer(c->local.inspectStaging(c.getArgument(0)));
        when(storage.inspect(anyString(),anyString())).thenAnswer(c->local.inspect(c.getArgument(0),c.getArgument(1)));
        when(storage.inspectForDelete(anyString(),anyString())).thenAnswer(c->
                local.inspectForDelete(c.getArgument(0),c.getArgument(1)));
        return local;
    }

    private void closeLocalStorage(LocalMediaStorage local) throws Exception {
        ReflectionTestUtils.invokeMethod(local,"releaseInstanceLock");
    }

    private void restartStorage(LocalMediaStorage local,Path root) throws Exception {
        closeLocalStorage(local);
    }

    private MediaUploadAdmission.Attempt prepareUpload(LocalMediaStorage local,long mediaId,byte[] bytes) throws Exception {
        var attempt=uploadAdmission.admit(robot,mediaId);
        var staged=local.stage(attempt.stagingToken().toString(),new ByteArrayInputStream(bytes),bytes.length);
        Boolean prepared=new TransactionTemplate(manager).execute(tx->operationTransitions.prepareUpload(
                mediaId,attempt.operationId(),attempt.generation(),attempt.attemptToken(),staged.size(),
                staged.sha256(),"image/jpeg",LocalDateTime.now(ZoneOffset.UTC)));
        assertThat(prepared).isTrue();
        return attempt;
    }

    private void recoverUploads() throws Exception {
        var recovery=new MediaUploadRecovery(jdbc,storage,operationTransitions,finalizer,uploadAdmission,
                uploadReadiness,operationLock,manager);
        recovery.run(new org.springframework.boot.DefaultApplicationArguments(new String[0]));
    }

    private long quota(String column) {
        return jdbc.queryForObject("select "+column+" from media_quota_account where account_id='vps'",Long.class);
    }

    private void assertOperation(UUID operationId,String expected) {
        assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",
                String.class,operationId)).isEqualTo(expected);
    }

    private long nextGeneration(long mediaId) {
        return jdbc.queryForObject("select coalesce(max(generation),0)+1 from media_storage_operation where media_id=?",
                Long.class,mediaId);
    }

    private UUID prepareDeleteRecord(long mediaId,LocalMediaStorage local) throws Exception {
        Media stored=row(mediaId);
        var evidence=local.inspectForDelete(stored.getObjectKey(),stored.getMimeType());
        Long previous=jdbc.queryForObject("select coalesce(max(generation),0) from media_storage_operation where media_id=?",
                Long.class,mediaId);
        UUID operation=UUID.randomUUID();
        jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                    object_key,status,expected_size,expected_sha256,content_type,device_id,inode,mount_identity,
                    created_at,updated_at)
                values (?,?,?,?,'DELETE',?,'DELETE_PREPARED',?,?,?,?,?,?,?,?)
                """,operation,mediaId,previous+1,UUID.randomUUID(),stored.getObjectKey(),evidence.object().size(),
                evidence.object().sha256(),evidence.object().contentType(),evidence.deviceId(),evidence.inode(),
                evidence.mountIdentity(),LocalDateTime.now(ZoneOffset.UTC),LocalDateTime.now(ZoneOffset.UTC));
        return operation;
    }

    @Test void operationForeignKeyInsertAndUpdateWaitForLockedMedia() throws Exception {
        long first=capture(),target=capture();UUID existing=UUID.randomUUID(),candidate=UUID.randomUUID();
        long firstGeneration=nextGeneration(first),targetGeneration=nextGeneration(target);
        jdbc.update("""
            insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,created_at,updated_at)
            values (?,?,?,?,'UPLOAD',?,?,'RECEIVING',now(),now())
            """,existing,first,firstGeneration,UUID.randomUUID(),"media/test-"+existing,UUID.randomUUID());
        var locked=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newSingleThreadExecutor();
        try {
            var holder=pool.submit(()->new TransactionTemplate(manager).execute(tx->{
                jdbc.queryForObject("select media_id from media where media_id=? for update",Long.class,target);locked.countDown();
                try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
            }));
            assertThat(locked.await(5,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                jdbc.execute("set local lock_timeout='300ms'");
                jdbc.update("""
                    insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,created_at,updated_at)
                    values (?,?,?,?,'UPLOAD',?,?,'RECEIVING',now(),now())
                    """,candidate,target,targetGeneration,UUID.randomUUID(),"media/test-"+candidate,UUID.randomUUID());
            })).satisfies(e->assertThat(sqlState(e)).isEqualTo("55P03"));
            assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                jdbc.execute("set local lock_timeout='300ms'");
                jdbc.update("update media_storage_operation set media_id=? where operation_id=?",target,existing);
            })).satisfies(e->assertThat(sqlState(e)).isEqualTo("55P03"));
            assertThat(jdbc.queryForObject("select media_id from media_storage_operation where operation_id=?",Long.class,existing)).isEqualTo(first);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where operation_id=?",Long.class,candidate)).isZero();
            release.countDown();assertThat(holder.get(5,TimeUnit.SECONDS)).isTrue();
        } finally {release.countDown();pool.shutdownNow();jdbc.update("delete from media_storage_operation where operation_id in (?,?)",existing,candidate);}
    }

    @Test void parentDeleteWaitsForUncommittedForeignKeyThenRejectsCommittedReference() throws Exception {
        long id=capture();UUID operation=UUID.randomUUID();long generation=nextGeneration(id);
        Long event=jdbc.queryForObject("select mission_event_id from media where media_id=?",Long.class,id);
        var inserted=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newSingleThreadExecutor();
        try {
            var child=pool.submit(()->new TransactionTemplate(manager).execute(tx->{
                jdbc.update("""
                    insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,created_at,updated_at)
                    values (?,?,?,?,'UPLOAD',?,?,'RECEIVING',now(),now())
                    """,operation,id,generation,UUID.randomUUID(),"media/test-"+operation,UUID.randomUUID());
                inserted.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
            }));
            assertThat(inserted.await(5,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                jdbc.execute("set local lock_timeout='300ms'");jdbc.update("delete from media where media_id=?",id);
            })).satisfies(e->assertThat(sqlState(e)).isEqualTo("55P03"));
            release.countDown();assertThat(child.get(5,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->jdbc.update("delete from media where media_id=?",id)))
                    .satisfies(e->assertThat(sqlState(e)).isEqualTo("23503"));
            assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->jdbc.update("delete from mission_event where mission_event_id=?",event)))
                    .satisfies(e->assertThat(sqlState(e)).isEqualTo("23503"));
            assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,operation)).isEqualTo("RECEIVING");
        }finally{release.countDown();pool.shutdownNow();jdbc.update("delete from media_storage_operation where operation_id=?",operation);}
    }

    @Test void explicitDeleteRejectsUnresolvedUpload() throws Exception {
        for (String state : java.util.List.of("RECEIVING", "PREPARED")) {
            long id=capture(); UUID operation=UUID.randomUUID();long generation=nextGeneration(id);
            try {
                jdbc.update("""
                    insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                        object_key,staging_token,status,expected_size,expected_sha256,content_type,created_at,updated_at)
                    values (?,?,?,?,'UPLOAD',?,?,?, ?,?,?,now(),now())
                    """,operation,id,generation,UUID.randomUUID(),"media/test-"+operation,UUID.randomUUID(),state,
                    state.equals("PREPARED")?1L:null,state.equals("PREPARED")?"a".repeat(64):null,state.equals("PREPARED")?"image/jpeg":null);
                String previous=row(id).getUploadStatus();
                assertThatThrownBy(()->mediaService.delete(owner,id)).isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,
                        e->assertThat(e.code()).isEqualTo("MEDIA_OPERATION_PENDING"));
                assertThat(row(id).getUploadStatus()).isEqualTo(previous);
                assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,operation)).isEqualTo(state);
                verify(storage,never()).delete(anyString());
            } finally {jdbc.update("delete from media_storage_operation where operation_id=?",operation);}
        }
    }

    @Test void deferredMemberTriggerWaitsForHouseAtCommitWhenMediaAlreadyLocked() throws Exception {
        long id=capture();
        Long house=jdbc.queryForObject("""
            select r.house_id from media m join mission_event e on e.mission_event_id=m.mission_event_id
            join mission mi on mi.mission_id=e.mission_id join robot r on r.robot_id=mi.robot_id where m.media_id=?
            """,Long.class,id);
        Long member=jdbc.queryForObject("select house_member_id from house_member where house_id=? and account_id=?",Long.class,house,owner);
        var locked=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newSingleThreadExecutor();
        try {
            var holder=pool.submit(()->new TransactionTemplate(manager).execute(tx->{
                jdbc.queryForObject("select house_id from house where house_id=? for update",Long.class,house);
                locked.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
            }));
            assertThat(locked.await(5,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                jdbc.execute("set local lock_timeout='300ms'");
                jdbc.queryForObject("select media_id from media where media_id=? for update",Long.class,id);
                jdbc.update("update house_member set display_name=display_name where house_member_id=?",member);
            })).satisfies(e->{
                Throwable current=e;String state=null;
                while(current!=null){if(current instanceof java.sql.SQLException sql){state=sql.getSQLState();break;}current=current.getCause();}
                assertThat(state).isEqualTo("55P03");
            });
            Boolean rowLockAvailable=new TransactionTemplate(manager).execute(tx->media.lockById(id).isPresent());
            assertThat(rowLockAvailable).isTrue();
            release.countDown();assertThat(holder.get(5,TimeUnit.SECONDS)).isTrue();
        } finally {release.countDown();pool.shutdownNow();}
    }

    @Test void retentionRechecksOperationAfterWaitingForMediaMutex() throws Exception {
        long id = evidence(true).media(); UUID operation = UUID.randomUUID();long generation=nextGeneration(id);
        var thread = new AtomicReference<Thread>(); var started = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = operationLock.withLock(id, () -> {
                var result = pool.submit(() -> { thread.set(Thread.currentThread()); started.countDown(); return cleanup.run(days(8), false); });
                try {
                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (System.nanoTime() < deadline && !waitingForMutex(thread.get())) Thread.onSpinWait();
                    assertThat(waitingForMutex(thread.get())).isTrue();
                    jdbc.update("""
                        insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                            object_key,staging_token,status,created_at,updated_at)
                        values (?,?,?,?,'UPLOAD',?,?,'RECEIVING',now(),now())
                        """, operation, id, generation, UUID.randomUUID(), "media/test-" + operation, UUID.randomUUID());
                    return result;
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            });
            assertThat(pending.get(10, TimeUnit.SECONDS).deleted()).isZero();
            assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
            verify(storage, never()).delete(anyString());
        } finally { pool.shutdownNow(); jdbc.update("delete from media_storage_operation where operation_id=?", operation); }
    }

    private static boolean waitingForMutex(Thread thread) {
        if (thread == null || thread.getState() != Thread.State.WAITING) return false;
        for (StackTraceElement frame : thread.getStackTrace())
            if (frame.getClassName().equals(com.hsmibot.media.service.MediaOperationLock.class.getName()) && frame.getMethodName().equals("withLocks")) return true;
        return false;
    }

    @Test void uploadFinalizerWaitsForSameMutexBeforeInspectionAndDatabase() throws Exception {
        long id = capture();
        clearInvocations(storage);
        var expected = new MediaStorage.StoredObject(row(id).getObjectKey(), "image/jpeg", 1, "a".repeat(64));
        when(storage.inspect(expected.objectKey(), expected.contentType())).thenReturn(expected);
        var held = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holder = pool.submit(() -> operationLock.withLock(id, () -> {
                held.countDown();
                try { if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return null;
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            var finalizing = pool.submit(() -> { started.countDown(); return finalizer.finalizePublished(id, UUID.randomUUID(), 1, UUID.randomUUID(), expected, LocalDateTime.now()); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> finalizing.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            verify(storage, never()).inspect(anyString(), anyString());
            Boolean rowLockAvailable = new TransactionTemplate(manager).execute(tx -> media.lockById(id).isPresent());
            assertThat(rowLockAvailable).isTrue();
            release.countDown(); holder.get(10, TimeUnit.SECONDS);
            assertThat(finalizing.get(10, TimeUnit.SECONDS)).isFalse();
            verify(storage).inspect(expected.objectKey(), expected.contentType());
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void deleteWaitsWhileUploadPublishesAndFinalizesUnderSameMutex() throws Exception {
        long id = capture(); String key = row(id).getObjectKey();
        UUID operation = UUID.randomUUID(), attempt = UUID.randomUUID(), staging = UUID.randomUUID();long generation=nextGeneration(id);
        String account = "mutex-" + UUID.randomUUID(); String hash = sha256(new byte[2]);
        var staged = new MediaStorage.StagedObject(staging.toString(), 2, hash);
        var expected = new MediaStorage.StoredObject(key, "image/jpeg", 2, hash);
        var publishing = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            jdbc.update("update media set upload_status='PENDING', storage_provider=null, storage_sha256=null, storage_size_bytes=null where media_id=?", id);
            jdbc.update("insert into media_quota_account values (?,100,0,2,now())", account);
            jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,expected_size,expected_sha256,content_type,created_at,updated_at)
                values (?,?,?,?,'UPLOAD',?,?,'PREPARED',2,?,'image/jpeg',now(),now())
                """, operation, id, generation, attempt, key, staging, hash);
            jdbc.update("insert into media_quota_reservation values (?,?,0,2,'HELD',now(),now())", operation, account);
            doAnswer(call -> {
                publishing.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout");
                mediaBytes.put(key,new byte[2]);
                return expected;
            }).when(storage).publish(key, "image/jpeg", staged);
            doReturn(expected).when(storage).inspect(key, "image/jpeg");
            var upload = pool.submit(() -> finalizer.publishAndFinalize(id, operation, generation, attempt, key, "image/jpeg", staged, LocalDateTime.now()));
            assertThat(publishing.await(10, TimeUnit.SECONDS)).isTrue();
            var deletion = pool.submit(() -> { started.countDown(); mediaService.delete(owner, id); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> deletion.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            Boolean rowLockAvailable = new TransactionTemplate(manager).execute(tx -> media.lockById(id).isPresent());
            assertThat(rowLockAvailable).isTrue();
            release.countDown(); assertThat(upload.get(10, TimeUnit.SECONDS)).isTrue(); deletion.get(10, TimeUnit.SECONDS);
            assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
            verify(storage).publish(key, "image/jpeg", staged);
            verify(storage).delete(key);
        } finally {
            release.countDown(); pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id=?", operation);
            jdbc.update("delete from media_storage_operation where operation_id=?", operation);
            jdbc.update("delete from media_quota_account where account_id=?", account);
        }
    }

    @Test void retentionWaitsWhileUploadFinalizerInspectsUnderSameMutex() throws Exception {
        long id = evidence(true).media(); String key = row(id).getObjectKey();
        var expected = new MediaStorage.StoredObject(key, "image/jpeg", 1, "a".repeat(64));
        var inspecting = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            when(storage.inspect(key, "image/jpeg")).thenAnswer(call -> {
                inspecting.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout"); return expected;
            });
            var finalizing = pool.submit(() -> finalizer.finalizePublished(id, UUID.randomUUID(), 1, UUID.randomUUID(), expected, LocalDateTime.now()));
            assertThat(inspecting.await(10, TimeUnit.SECONDS)).isTrue();
            var retained = pool.submit(() -> { started.countDown(); return cleanup.run(days(8), false); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> retained.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            Boolean rowLockAvailable = new TransactionTemplate(manager).execute(tx -> media.lockById(id).isPresent());
            assertThat(rowLockAvailable).isTrue();
            release.countDown(); assertThat(finalizing.get(10, TimeUnit.SECONDS)).isFalse();
            assertThat(retained.get(10, TimeUnit.SECONDS).deleted()).isEqualTo(1);
            assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void uploadStatusWaitsForFinalizerAndCannotDowngradeAvailable() throws Exception {
        long id = capture(); String key = row(id).getObjectKey();
        var expected = new MediaStorage.StoredObject(key, "image/jpeg", 1, "a".repeat(64));
        var inspecting = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            when(storage.inspect(key, "image/jpeg")).thenAnswer(call -> {
                inspecting.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout"); return expected;
            });
            var finalizing = pool.submit(() -> finalizer.finalizePublished(id, UUID.randomUUID(), 1, UUID.randomUUID(), expected, LocalDateTime.now()));
            assertThat(inspecting.await(10, TimeUnit.SECONDS)).isTrue();
            var status = pool.submit(() -> { started.countDown(); return mediaService.uploadStatus(owner,id,new MediaUploadStatusRequest("PENDING",null)); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> status.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); assertThat(finalizing.get(10, TimeUnit.SECONDS)).isFalse();
            assertThatThrownBy(() -> status.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(IllegalArgumentException.class);
            assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
        } finally { release.countDown(); pool.shutdownNow(); }
    }
}
