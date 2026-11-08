package com.hsmibot.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;

/** Isolated Mission-to-HTTP-to-local-storage integration; MQTT wire remains mocked. */
@EnabledIfEnvironmentVariable(named="ISOLATED_SCHEMA_TEST_URL",matches="jdbc:postgresql://(127\\.0\\.0\\.1|host\\.docker\\.internal):[0-9]+/flyway_full_test")
class MissionMediaHttpIntegrationTest extends MediaRetentionIntegrationTest {
    @DynamicPropertySource static void postgres(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",()->System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.datasource.username",()->"lab");
        properties.add("spring.datasource.password",MissionMediaHttpIntegrationTest::password);
        properties.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");
        properties.add("spring.jpa.database-platform",()->"org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto",()->"validate");
        properties.add("spring.flyway.enabled",()->true);
        properties.add("spring.flyway.url",()->System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.flyway.user",()->"lab");
        properties.add("spring.flyway.password",MissionMediaHttpIntegrationTest::password);
    }
    private static String password() {
        String password=System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
        if(password==null || password.isBlank())throw new IllegalStateException("ISOLATED_SCHEMA_TEST_PASSWORD is required");
        return password;
    }
    public static final class BackendWorker {
        public static void main(String[] args) throws Exception {
            String marker=Arrays.stream(args).filter(a->a.startsWith("--worker.marker="))
                    .map(a->a.substring("--worker.marker=".length())).findFirst().orElseThrow();
            String[] springArgs=Arrays.stream(args).filter(a->!a.startsWith("--worker.")).toArray(String[]::new);
            try(var context=org.springframework.boot.SpringApplication.run(com.hsmibot.HsmibotApplication.class,springArgs)) {
                Files.writeString(Path.of(marker),"SERVE");
                new java.util.concurrent.CountDownLatch(1).await();
            }
        }
    }
    @Test void missionCaptureUsesRealHttpAndLocalStorageThroughEvent(@TempDir Path temp) throws Exception {
        assertThat(System.getProperty("os.name").toLowerCase()).contains("linux");
        Assumptions.assumeTrue("ext4".equalsIgnoreCase(Files.getFileStore(temp).type()),
                "Run this process test with java.io.tmpdir on ext4");
        String password=System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
        assertThat(password).isNotBlank();
        long missionId=mission("EXECUTE_ACTION","CAPTURE_MEDIA",java.util.Map.of("schemaVersion",1,"mode","SNAPSHOT"));
        var command=command(missionId);
        long stepId=stepId(command), mediaId=input(command).path("media_id").asLong();
        assertThat(mediaId).isPositive();
        long eventId=new TransactionTemplate(manager).execute(tx->{
            var event=media.findById(mediaId).orElseThrow().getMissionEvent();
            assertThat(event.getMission().getMissionId()).isEqualTo(missionId);
            assertThat(event.getMissionStep().getMissionStepId()).isEqualTo(stepId);
            return event.getMissionEventId();
        });
        byte[] content=new byte[8192];
        new java.util.Random(20261108).nextBytes(content);
        String sha=sha256(content);
        long publishedBefore=quota("published_bytes"), reservedBefore=quota("reserved_bytes");
        Path root=temp.resolve("mission-media"), marker=temp.resolve("mission.ready"), log=temp.resolve("mission.log");
        int port; try(var socket=new java.net.ServerSocket(0)){port=socket.getLocalPort();}
        var backend=startBackendProcess(Path.of(System.getProperty("java.home"),"bin","java"),
                System.getProperty("surefire.test.class.path"),password,root,marker,log,"SERVE",robot,mediaId,port,true);
        try {
            awaitBackendMarker(backend,marker,log);
            Path secondMarker=temp.resolve("second-backend.ready"), secondLog=temp.resolve("second-backend.log");
            var second=startBackendProcess(Path.of(System.getProperty("java.home"),"bin","java"),
                    System.getProperty("surefire.test.class.path"),password,root,secondMarker,secondLog,"SERVE",robot,mediaId,0,false);
            try {
                assertThat(second.waitFor(240,TimeUnit.SECONDS)).as("competing Backend exits while root is locked").isTrue();
                assertThat(second.exitValue()).isNotZero();
                assertThat(Files.exists(secondMarker)).isFalse();
                assertThat(Files.readString(secondLog)).contains("Media storage is already owned by another backend process");
                assertThat(backend.isAlive()).isTrue();
            } finally { stopBackendProcess(second); }
            var client=java.net.http.HttpClient.newHttpClient();
            // Keep the multipart body incomplete until admission is visible, then drop the connection.
            try (var disconnected=new java.net.Socket("127.0.0.1",port)) {
                var out=disconnected.getOutputStream();
                String partial="POST /api/gateway/robots/"+robot+"/media/"+mediaId+"/upload HTTP/1.1\r\n"+
                        "Host: localhost\r\nX-Robot-Gateway-Key: retention-test-key\r\n"+
                        "Content-Type: multipart/form-data; boundary=disconnect-boundary\r\n"+
                        "Content-Length: 1000000\r\n\r\n--disconnect-boundary\r\n"+
                        "Content-Disposition: form-data; name=\"file\"; filename=\"capture.jpg\"\r\n"+
                        "Content-Type: image/jpeg\r\n\r\npartial";
                out.write(partial.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                out.flush();
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
                while(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status='RECEIVING'",Long.class,mediaId)==0 && System.nanoTime()<deadline)
                    Thread.sleep(50);
                assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status='RECEIVING'",Long.class,mediaId)).isEqualTo(1);
            }
            long disconnectDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
            while((quota("reserved_bytes")!=reservedBefore || jdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status='RECEIVING'",Long.class,mediaId)!=0) && System.nanoTime()<disconnectDeadline)
                Thread.sleep(50);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(row(mediaId).getUploadStatus()).isNotEqualTo("AVAILABLE");
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status='ABORTED'",Long.class,mediaId)).isEqualTo(1);
            try(var staging=Files.list(root.resolve(".staging"))) { assertThat(staging).isEmpty(); }
            var rejectedUpload=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:"+port+
                    "/api/gateway/robots/"+robot+"/media/"+mediaId+"/upload"))
                    .header("X-Robot-Gateway-Key","retention-test-key")
                    .header("Content-Type","multipart/form-data; boundary=bad-media-boundary")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(multipart(content,"bad-media-boundary","text/plain"))).build();
            var rejected=client.send(rejectedUpload,java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(400);
            assertThat(json.readTree(rejected.body()).path("code").asText()).isEqualTo("MEDIA_TYPE_MISMATCH");
            assertThat(row(mediaId).getUploadStatus()).isNotEqualTo("AVAILABLE");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            var upload=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:"+port+
                    "/api/gateway/robots/"+robot+"/media/"+mediaId+"/upload"))
                    .header("X-Robot-Gateway-Key","retention-test-key")
                    .header("Content-Type","multipart/form-data; boundary=mission-media-boundary")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(multipart(content,"mission-media-boundary"))).build();
            var uploaded=client.send(upload,java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(uploaded.statusCode()).as(uploaded.body()).isEqualTo(200);
            var result=json.readTree(uploaded.body()).path("data");
            assertThat(result.path("id").asLong()).isEqualTo(mediaId);
            assertThat(result.path("uploadStatus").asText()).isEqualTo("AVAILABLE");
            assertThat(result.path("mimeType").asText()).isEqualTo("image/jpeg");
            assertThat(result.path("fileSize").asLong()).isEqualTo(content.length);
            assertThat(result.path("sha256").asText()).isEqualTo(sha);
            var canonical=root.resolve("objects").resolve(result.path("objectKey").asText());
            assertThat(Files.readAllBytes(canonical)).containsExactly(content);
            var retried=client.send(upload,java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(retried.statusCode()).as(retried.body()).isEqualTo(200);
            assertThat(json.readTree(retried.body()).path("data").path("id").asLong()).isEqualTo(mediaId);
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+content.length);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            assertThat(jdbc.queryForObject("select count(*) from media where mission_event_id=?",Long.class,eventId)).isEqualTo(1);
            succeed(missionId,command,json.createObjectNode().put("action","CAPTURE_MEDIA").put("mode","SNAPSHOT")
                    .put("media_id",mediaId).put("mime_type","image/jpeg").put("size_bytes",content.length)
                    .putNull("duration_seconds").put("upload_status","AVAILABLE"));
            var list=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:"+port+
                    "/api/media/event/"+eventId)).header("Authorization","Bearer "+accessToken(owner)).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
            var entries=json.readTree(list.body()).path("data");
            assertThat(entries.size()).isEqualTo(1);
            assertThat(entries.get(0).path("id").asLong()).isEqualTo(mediaId);
            assertThat(entries.get(0).path("missionEventId").asLong()).isEqualTo(eventId);
            assertThat(entries.get(0).path("sha256").asText()).isEqualTo(sha);
            var downloaded=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:"+port+
                    "/api/media/"+mediaId+"/content")).header("Authorization","Bearer "+accessToken(owner)).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.ofByteArray());
            assertThat(downloaded.statusCode()).isEqualTo(200);
            assertThat(downloaded.body()).containsExactly(content);
            assertThat(sha256(downloaded.body())).isEqualTo(sha);
            assertThat(row(mediaId).getMediaSource()).isEqualTo("USER_REQUEST");
            cleanup.run(days(400),false);
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("AVAILABLE");
            assertThat(Files.readAllBytes(canonical)).containsExactly(content);
            var delete=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:"+port+
                    "/api/media/"+mediaId)).header("Authorization","Bearer "+accessToken(owner)).DELETE().build();
            var deleted=client.send(delete,java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(204);
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("DELETED");
            assertThat(Files.exists(canonical)).isFalse();
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            var afterDelete=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:"+port+
                    "/api/media/"+mediaId+"/content")).header("Authorization","Bearer "+accessToken(owner)).GET().build(),
                    java.net.http.HttpResponse.BodyHandlers.discarding());
            assertThat(afterDelete.statusCode()).isEqualTo(404);
        } finally { stopBackendProcess(backend); }
        Path recoveryMarker=temp.resolve("recovery.ready"), recoveryLog=temp.resolve("recovery.log");
        var restarted=startBackendProcess(Path.of(System.getProperty("java.home"),"bin","java"),
                System.getProperty("surefire.test.class.path"),password,root,recoveryMarker,recoveryLog,"RECOVER",0,0,0,false);
        try {
            awaitBackendMarker(restarted,recoveryMarker,recoveryLog);
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("DELETED");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            assertThat(jdbc.queryForObject("select count(*) from media where mission_event_id=?",Long.class,eventId)).isEqualTo(1);
            var deletion=jdbc.queryForMap("select status,accounting_status,expected_size,expected_sha256 from media_storage_operation where media_id=? and operation_type='DELETE' order by generation desc limit 1",mediaId);
            assertThat(deletion.get("status")).isEqualTo("FINALIZED");
            assertThat(deletion.get("accounting_status")).isEqualTo("APPLIED");
            assertThat(((Number)deletion.get("expected_size")).longValue()).isEqualTo(content.length);
            assertThat(deletion.get("expected_sha256")).isEqualTo(sha);
            assertThat(Files.exists(root.resolve("objects").resolve(row(mediaId).getObjectKey()))).isFalse();
        } finally { stopBackendProcess(restarted); }
    }

    @Test @EnabledIfEnvironmentVariable(named="ROBOT_AGENT_SOURCE",matches=".+")
    void realRobotCaptureClientUploadsAndCompletesMission(@TempDir Path temp) throws Exception {
        long missionId=mission("EXECUTE_ACTION","CAPTURE_MEDIA",java.util.Map.of("schemaVersion",1,"mode","SNAPSHOT"));
        var command=command(missionId);long mediaId=input(command).path("media_id").asLong();
        long step=stepId(command),publishedBefore=quota("published_bytes"),reservedBefore=quota("reserved_bytes");
        Path root=temp.resolve("robot-media"),marker=temp.resolve("robot-backend.ready"),log=temp.resolve("robot-backend.log");
        int port;try(var socket=new java.net.ServerSocket(0)){port=socket.getLocalPort();}
        var backend=startBackendProcess(Path.of(System.getProperty("java.home"),"bin","java"),
                System.getProperty("surefire.test.class.path"),password(),root,marker,log,"SERVE",robot,mediaId,port,true);
        try {
            awaitBackendMarker(backend,marker,log);
            Path clientLog=temp.resolve("robot-client.log");
            var process=new ProcessBuilder(System.getenv().getOrDefault("ROBOT_PYTHON","python"),
                    Path.of(System.getProperty("user.dir"),"src","test","fixtures","robot_capture_client.py").toString(),
                    "http://127.0.0.1:"+port,robot.toString(),Long.toString(mediaId),temp.toString())
                    .redirectErrorStream(true).redirectOutput(clientLog.toFile());
            String gateway=System.getenv("ROBOT_GATEWAY_SOURCE"),dependencies=System.getenv("ROBOT_PYTHON_DEPS");
            assertThat(gateway).as("ROBOT_GATEWAY_SOURCE is required for Robot Gateway integration").isNotBlank();
            String pythonPath=System.getenv("ROBOT_AGENT_SOURCE")+java.io.File.pathSeparator+gateway;
            if(dependencies!=null && !dependencies.isBlank())pythonPath+=java.io.File.pathSeparator+dependencies;
            process.environment().put("PYTHONPATH",pythonPath);
            process.environment().put("PYTHONDONTWRITEBYTECODE","1");
            var robotClient=process.start();
            assertThat(robotClient.waitFor(60,TimeUnit.SECONDS)).isTrue();
            assertThat(robotClient.exitValue()).as(Files.readString(clientLog)).isZero();
            var result=json.readTree(Files.readString(clientLog));
            assertThat(result.path("media_id").asLong()).isEqualTo(mediaId);
            assertThat(result.path("upload_status").asText()).isEqualTo("AVAILABLE");
            assertThat(row(mediaId).getUploadStatus()).isEqualTo("AVAILABLE");
            assertThat(quota("published_bytes")).isEqualTo(publishedBefore+8192);
            assertThat(quota("reserved_bytes")).isEqualTo(reservedBefore);
            succeed(missionId,command,(tools.jackson.databind.node.ObjectNode)result);
            assertThat(jdbc.queryForObject("select status from mission_step where mission_step_id=?",String.class,step)).isEqualTo("COMPLETED");
            assertThat(jdbc.queryForObject("select status from mission where mission_id=?",String.class,missionId)).isEqualTo("COMPLETED");
        } finally {stopBackendProcess(backend);}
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
        command.add(MissionMediaHttpIntegrationTest.BackendWorker.class.getName());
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
        return multipart(content,boundary,"image/jpeg");
    }

    private static byte[] multipart(byte[] content,String boundary,String contentType) {
        byte[] prefix=("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"capture.jpg\"\r\n"+
                "Content-Type: "+contentType+"\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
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

    private long quota(String column) {
        return jdbc.queryForObject("select "+column+" from media_quota_account where account_id='vps'",Long.class);
    }

}
