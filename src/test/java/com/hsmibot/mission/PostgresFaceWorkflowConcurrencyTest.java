package com.hsmibot.mission;

import com.hsmibot.media.service.MediaOperationLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Executes only against the disposable local PostgreSQL test database. */
@EnabledIfEnvironmentVariable(named="ISOLATED_SCHEMA_TEST_URL", matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/flyway_full_test")
class PostgresFaceWorkflowConcurrencyTest extends MissionPersonEvidenceIntegrationTest {
    @Autowired MediaOperationLock locks;
    @Autowired com.hsmibot.media.service.MediaService mediaService;
    @Autowired com.hsmibot.media.service.MediaRetentionCleanup retention;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired com.hsmibot.media.service.MediaUploadFinalizer finalizer;
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url", () -> System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        p.add("spring.datasource.username", () -> "lab"); p.add("spring.datasource.password", () -> {
            String password=System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
            if(password==null || password.isBlank())throw new IllegalStateException("ISOLATED_SCHEMA_TEST_PASSWORD is missing in test JVM");
            return password;
        });
        p.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        p.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        p.add("spring.jpa.hibernate.ddl-auto", () -> "validate"); p.add("spring.flyway.enabled", () -> false);
    }
    @Test void faceWorkflowWaitsForReservedMediaOutsideEvidence() throws Exception {
        long mission = started(detect()); var command = command(mission); var ids = ids(input(command));
        upload(ids[0], (byte)'A', 100); receive(result(mission, command, withEvidence("USABLE_FACE", new long[]{ids[0]}, 100), null));
        var thread = new AtomicReference<Thread>(); var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = locks.withLock(ids[2], () -> {
                var future = pool.submit(() -> { thread.set(Thread.currentThread()); return worker.analyze(stepId(command)); });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (System.nanoTime() < deadline && !waiting(thread.get())) Thread.onSpinWait();
                assertThat(waiting(thread.get())).isTrue();
                assertThat(step(mission,"Có người?").status()).isEqualTo("RUNNING");
                return future;
            });
            assertThat(pending.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(missionStatus(mission)).isEqualTo("COMPLETED");
            assertThat(pool.submit(() -> locks.withLocks(java.util.Arrays.stream(ids).boxed().toList(), () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
        } finally { pool.shutdownNow(); }
    }
    @Test void deletionDuringAnalysisInvalidatesFaceSnapshot() throws Exception {
        long mission = started(detect()); var command = command(mission); var ids = ids(input(command));
        upload(ids[0], (byte)'A', 100); receive(result(mission, command, withEvidence("USABLE_FACE", new long[]{ids[0]}, 100), null));
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            return new java.io.ByteArrayInputStream(stored.get((String)call.getArgument(0)));
        }).when(storage).open(anyString());
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = pool.submit(() -> worker.analyze(stepId(command)));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            mediaService.delete(owner, ids[0]);
            release.countDown();
            assertThat(pending.get(10, TimeUnit.SECONDS)).isFalse();
            assertThat(uploadStatus(ids[0])).isEqualTo("DELETED");
            assertThat(step(mission,"Có người?").status()).isEqualTo("RUNNING");
            assertThat(missionStatus(mission)).isEqualTo("RUNNING");
        } finally { release.countDown(); pool.shutdownNow(); }
    }
    @Test void retentionDoesNotDeleteEvidenceWhileFaceAnalysisIsRunning() throws Exception {
        long mission=started(detect()); var command=command(mission); var ids=ids(input(command));
        upload(ids[0],(byte)'A',100); receive(result(mission,command,withEvidence("USABLE_FACE",new long[]{ids[0]},100),null));
        String key=jdbc.queryForObject("select object_key from media where media_id=?",String.class,ids[0]);
        jdbc.update("update media set uploaded_at=now()-interval '30 days', expires_at=timestamp '1900-01-01' where media_id=?",ids[0]);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        doAnswer(call->{entered.countDown();if(!release.await(15,TimeUnit.SECONDS))throw new IllegalStateException("timeout");return new java.io.ByteArrayInputStream(stored.get((String)call.getArgument(0)));}).when(storage).open(anyString());
        var pool=Executors.newSingleThreadExecutor();
        try{
            var analysis=pool.submit(()->worker.analyze(stepId(command)));
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            assertThat(media.retentionDue(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC),org.springframework.data.domain.PageRequest.of(0,50))).contains(ids[0]);
            retention.run(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC),false);
            assertThat(uploadStatus(ids[0])).isEqualTo("AVAILABLE"); verify(storage,never()).delete(key);
            assertThat(missionStatus(mission)).isEqualTo("RUNNING");
            release.countDown();assertThat(analysis.get(10,TimeUnit.SECONDS)).isTrue();
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void faceAnalysisWaitsForFinalizerAndRechecksOperation() throws Exception {
        long mission=started(detect());var command=command(mission);var ids=ids(input(command));
        upload(ids[0],(byte)'A',100);receive(result(mission,command,withEvidence("USABLE_FACE",new long[]{ids[0]},100),null));
        long target=ids[1];var op=java.util.UUID.randomUUID();var token=java.util.UUID.randomUUID();
        String key="media/face-test-"+op,hash="a".repeat(64),account="face-"+op;
        var object=new com.hsmibot.media.service.MediaStorage.StoredObject(key,"image/jpeg",2,hash);
        jdbc.update("update media set upload_status='UPLOADING' where media_id=?",target);
        jdbc.update("insert into media_quota_account values (?,100,0,2,now())",account);
        jdbc.update("""
            insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,expected_size,expected_sha256,content_type,created_at,updated_at)
            values (?,?,1,?,'UPLOAD',?,?,'PREPARED',2,?,'image/jpeg',now(),now())
            """,op,target,token,key,java.util.UUID.randomUUID(),hash);
        jdbc.update("insert into media_quota_reservation values (?,?,0,2,'HELD',now(),now())",op,account);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var analysisThread=new AtomicReference<Thread>();
        when(storage.inspect(key,"image/jpeg")).thenAnswer(call->{entered.countDown();if(!release.await(15,TimeUnit.SECONDS))throw new java.io.IOException("timeout");return object;});
        var pool=Executors.newFixedThreadPool(2);
        try{
            var finishing=pool.submit(()->finalizer.finalizePublished(target,op,1,token,object,java.time.LocalDateTime.now()));
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var analysis=pool.submit(()->{analysisThread.set(Thread.currentThread());return worker.analyze(stepId(command));});
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(System.nanoTime()<deadline&&!waiting(analysisThread.get()))Thread.onSpinWait();
            assertThat(waiting(analysisThread.get())).isTrue();assertThat(uploadStatus(target)).isEqualTo("UPLOADING");
            assertThat(step(mission,"Có người?").status()).isEqualTo("RUNNING");
            release.countDown();assertThat(finishing.get(10,TimeUnit.SECONDS)).isTrue();assertThat(analysis.get(10,TimeUnit.SECONDS)).isTrue();
            assertThat(uploadStatus(target)).isEqualTo("AVAILABLE");assertThat(missionStatus(mission)).isEqualTo("COMPLETED");
        }finally{release.countDown();pool.shutdownNow();jdbc.update("delete from media_quota_reservation where operation_id=?",op);jdbc.update("delete from media_storage_operation where operation_id=?",op);jdbc.update("delete from media_quota_account where account_id=?",account);}
    }
    private static boolean waiting(Thread thread) {
        if (thread == null || thread.getState() != Thread.State.WAITING) return false;
        for (var frame : thread.getStackTrace()) if (frame.getClassName().equals(MediaOperationLock.class.getName()) && frame.getMethodName().equals("withLocks")) return true;
        return false;
    }
}
