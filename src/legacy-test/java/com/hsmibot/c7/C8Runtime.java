package com.hsmibot.c7;

import com.hsmibot.HsmibotApplication;
import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.*;
import tools.jackson.databind.JsonNode;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.time.*;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;

/** Operator executable on the harness classpath. Real production HTTP/MQTT; no fake principal/transport. */
public final class C8Runtime {
    private static Path ownedAttempt;
    record Plan(Path file,JsonNode json,Fixture fixture,C8BoundedLauncher.Launch launch) {}
    static Path owned(Path path) throws Exception {
        require(path.isAbsolute(),"C8_ABSOLUTE_PRIVATE_PATH_REQUIRED");path=privateFile(path);
        require(((Number)Files.getAttribute(path,"unix:uid")).longValue()==new com.sun.security.auth.module.UnixSystem().getUid(),"C8_PRIVATE_OWNER_MISMATCH");
        for(Path p=path.getParent();p!=null;p=p.getParent())require(!Files.exists(p.resolve(".git")),"C8_PRIVATE_FILE_INSIDE_GIT");
        return path;
    }
    static Plan plan(Path file,boolean approved) throws Exception {
        require(approved,"C8_EXPLICIT_LIVE_APPROVAL_REQUIRED");file=owned(file);var n=C8NativeRobotSide.parse(Files.readString(file));
        require(n.path("enabled").isBoolean()&&n.path("enabled").asBoolean(),"C8_RUNTIME_DISABLED");
        require(URI.equals(n.path("brokerUri").asText()),"C8_CANONICAL_BROKER_REQUIRED");
        for(String key:List.of("dbProperties","bootstrapProperties","credentialFile","caCertificate","trustStore","trustStorePasswordFile","accessTokenFile","approvalFile"))owned(Path.of(n.path(key).asText()));
        require(ZoneId.systemDefault().equals(ZoneOffset.UTC)||ZoneId.systemDefault().getId().equals("UTC"),"C8_UTC_REQUIRED");
        var f=n.path("fixture");var fixture=new Fixture(C8NativeRobotSide.integer(f.path("ownerAccountId")),C8NativeRobotSide.integer(f.path("robotDatabaseId")),C8NativeRobotSide.integer(f.path("workflowId")));
        var r=n.path("robot");var launch=new C8BoundedLauncher.Launch(r.path("rosContainer").asText(),r.path("gatewayContainer").asText(),r.path("evidenceDirectory").asText(),r.path("stateDirectory").asText());
        require(launch.evidence().startsWith("/home/hsmibot/")&&!launch.evidence().contains("c7")&&!launch.evidence().startsWith(launch.stateDirectory()+"/"),"C8_ROBOT_EVIDENCE_SCOPE");
        var stamp=readJson(Path.of("target/c8-offline.json"));String fingerprint=fingerprint();
        require(fingerprint.equals(stamp.path("fingerprint").asText())&&Instant.parse(stamp.path("at").asText()).isAfter(Instant.now().minusSeconds(86400)),"C8_OFFLINE_VERIFICATION_STALE");
        var approval=C8NativeRobotSide.parse(Files.readString(owned(Path.of(n.path("approvalFile").asText()))));
        validateApproval(approval,fingerprint,sha(Files.readAllBytes(file)),Instant.now());
        return new Plan(file,n,fixture,launch);
    }
    static void validateApproval(JsonNode a,String fingerprint,String configHash,Instant now) {
        require("C8_WAIT_ONLY_ONCE".equals(a.path("scope").asText())&&fingerprint.equals(a.path("sourceFingerprint").asText())
                &&configHash.equals(a.path("configSha256").asText()),"C8_APPROVAL_SCOPE_MISMATCH");
        Instant at=Instant.parse(a.path("at").asText()),until=Instant.parse(a.path("expiresAt").asText());
        require(!at.isAfter(now)&&at.isAfter(now.minusSeconds(900))&&until.isAfter(now.plusSeconds(180))&&until.isBefore(at.plusSeconds(901)),"C8_APPROVAL_EXPIRED");
        for(String key:List.of("exclusiveBackend","exclusiveMqttPrincipal","mqttPublishAclReviewed","robotOwnerReady","backendOwnerReady","authorityValid","imageAndDdsReviewed","coverageReviewed"))
            require(a.path(key).isBoolean()&&a.path(key).asBoolean(),"C8_OWNER_PREFLIGHT_REQUIRED");
    }
    static String sha(byte[] bytes) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    static String fingerprint() throws Exception {
        var paths=new TreeSet<String>();
        for(String root:List.of("src/main","src/test/java/com/hsmibot/c7","scripts","target/classes","target/test-classes"))
            try(var walk=Files.walk(Path.of(root))){walk.filter(Files::isRegularFile).filter(p->!p.toString().contains("__pycache__")&&(root.startsWith("target/")||!root.equals("scripts")||p.toString().endsWith(".py"))).forEach(p->paths.add(p.toString()));}
        paths.add("pom.xml");paths.add("target/c7-classpath.txt");
        for(String name:List.of("robot-source","agent-supplement","observation-source","launcher-source"))paths.add("docs/c8-"+name+"-lock.json");
        var digest=MessageDigest.getInstance("SHA-256");
        for(String name:paths){digest.update((name+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));digest.update(Files.readAllBytes(Path.of(name)));}
        return HexFormat.of().formatHex(digest.digest());
    }
    static JsonNode sourceHashes() throws Exception {
        var hashes=JSON.createObjectNode();
        for(String name:List.of("robot-source","agent-supplement","observation-source","launcher-source"))
            for(var entry:readJson(Path.of("docs/c8-"+name+"-lock.json")).path("files").properties())hashes.set(entry.getKey(),entry.getValue());
        return hashes;
    }
    static ConfigurableApplicationContext boot(Config c,Fixture f,boolean enabled,C8Backend.Guard guard) throws Exception {
        var properties=C7Backend.application(c,f,enabled);properties.put("spring.profiles.active","c8-live");
        properties.put("spring.datasource.hikari.connection-timeout",5000);properties.put("spring.datasource.hikari.connection-init-sql","SET statement_timeout = '5s'");
        properties.put("spring.jpa.properties.jakarta.persistence.query.timeout",5000);
        var env=new StandardEnvironment();env.getPropertySources().addFirst(new MapPropertySource("c8-owned",properties));
        var builder=new SpringApplicationBuilder(HsmibotApplication.class).environment(env).profiles("c8-live");
        builder.initializers(ctx->ctx.getBeanFactory().addBeanPostProcessor(guard));builder.application().setRegisterShutdownHook(false);return builder.run();
    }
    static void artifacts(Config c) throws Exception {
        var credentials=readJson(privateFile(c.path("credentialFile")));
        require("hsmibot-backend-active".equals(credentials.path("username").asText())&&credentials.path("password").isTextual()
                &&!credentials.path("password").asText().isBlank()&&!credentials.path("password").asText().startsWith("$"),"C8_MQTT_PRINCIPAL_REQUIRED");
        java.security.cert.Certificate ca;
        try(var in=Files.newInputStream(privateFile(c.path("caCertificate")))){ca=CertificateFactory.getInstance("X.509").generateCertificate(in);}
        require(sha(ca.getEncoded()).equalsIgnoreCase(c.text("caSha256").replace(":","")),"C8_CA_PIN_MISMATCH");
        var store=KeyStore.getInstance("PKCS12");String password=Files.readString(privateFile(c.path("trustStorePasswordFile"))).stripTrailing();
        try(var in=Files.newInputStream(privateFile(c.path("trustStore")))){store.load(in,password.toCharArray());}
        boolean match=false;for(var aliases=store.aliases();aliases.hasMoreElements();)if(ca.equals(store.getCertificate(aliases.nextElement())))match=true;
        require(match,"C8_CA_NOT_TRUSTED");
    }
    static void database(Config c) throws Exception {
        history(c);
        try(var db=connect(c)) {
            db.setReadOnly(true);
            require(count(db,"select count(*) from account where system_role='ADMIN' and status='ACTIVE' and email_verified_at is not null")==1,"C8_EXISTING_ADMIN_REQUIRED");
            require(count(db,"select count(*) from workflow_run where status not in ('SUCCEEDED','FAILED','CANCELED')")==0
                    &&count(db,"select count(*) from gateway_command where status in ('QUEUED','DELIVERED')")==0,"C8_EXISTING_RUNTIME_OWNER");
            try(var s=db.createStatement();var r=s.executeQuery("select extract(epoch from clock_timestamp())")){require(r.next()&&Math.abs(r.getDouble(1)-Instant.now().toEpochMilli()/1000.0)<2,"C8_DB_CLOCK_SKEW");}
        }
    }
    static void history(Config c) throws Exception {
        // Reuse the existing checksum validator. A stalled read-only check never permits boot.
        var check=new java.util.concurrent.FutureTask<>(()->inspect(c));var worker=new Thread(check,"c8-readonly-history");worker.setDaemon(true);worker.start();
        try{check.get(15,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception e){check.cancel(true);throw new IllegalStateException("C8_DATABASE_HISTORY_UNVERIFIED");}
    }
    static final class HttpAccess implements C8Backend.RunAccess {
        interface Exchange {JsonNode call(String method,String path,String body);}
        final Exchange exchange;final long owner;
        HttpAccess(Exchange exchange,long owner){this.exchange=exchange;this.owner=owner;}
        void authenticate(){require(exchange.call("GET","/api/accounts/me",null).path("accountId").asLong()==owner,"C8_AUTHENTICATED_OWNER_MISMATCH");}
        public JsonNode create(Fixture f){authenticate();return exchange.call("POST","/api/workflows/"+f.workflow()+"/runs","{\"robotId\":"+f.robot()+"}");}
        public void start(long run){authenticate();exchange.call("POST","/api/workflow-runs/"+run+"/start",null);}
        public JsonNode get(long run){authenticate();return exchange.call("GET","/api/workflow-runs/"+run,null);}
        public void cancel(long run){authenticate();exchange.call("POST","/api/workflow-runs/"+run+"/cancel",null);}
    }
    static HttpAccess http(Config c,long owner) {
        var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        return new HttpAccess((method,path,body)->{
            try {
                String token=Files.readString(privateFile(c.path("accessTokenFile"))).strip();require(!token.isBlank()&&!token.contains("\n"),"C8_ACCESS_TOKEN_REQUIRED");
                // Existing production authentication/AccountEligibility/HouseAccess all remain in force.
                return C7Backend.http(client,c,token,method,path,body);
            }catch(Exception e){throw new IllegalStateException("C8_AUTHENTICATED_HTTP_FAILED");}
        },owner);
    }
    static void fixture(org.springframework.context.ApplicationContext app,Fixture f) {
        require(app.getBean(WorkflowRunRepository.class).findAll().stream().noneMatch(r->r.getWorkflow().getWorkflowId().equals(f.workflow())),"C8_FRESH_WORKFLOW_SCOPE_REQUIRED");
        var steps=app.getBean(TaskStepRepository.class).findByWorkflowTaskWorkflowWorkflowIdOrderByWorkflowTaskSequenceNoAscSequenceNoAsc(f.workflow());
        require(steps.size()==1,"C8_ONE_WAIT_DEFINITION_REQUIRED");var step=steps.getFirst();var input=JSON.readTree(step.getParamIn());
        require("CONDITION".equals(step.getStepType())&&"WAIT".equals(step.getAction())&&input.isObject()&&input.size()==1
                &&input.path("duration_seconds").isIntegralNumber()&&input.path("duration_seconds").canConvertToInt()&&input.path("duration_seconds").asInt()==1
                &&Objects.equals(step.getRetryCount(),0)&&Objects.equals(step.getTimeoutSeconds(),120),"C8_WAIT_DEFINITION_REQUIRED");
    }
    static void unusedWorkflow(java.sql.Connection db,Fixture fixture) throws Exception {
        // A new local attempt directory cannot make a previously used definition fresh.
        // Run under the canonical advisory lock, before any boot or scope reservation.
        try(var statement=db.prepareStatement("select 1 from workflow_run where workflow_id=?")) {
            statement.setQueryTimeout(5);statement.setLong(1,fixture.workflow());
            try(var rows=statement.executeQuery()){require(!rows.next(),"C8_FRESH_WORKFLOW_SCOPE_REQUIRED");}
        }
    }
    static void launchApproval(Path path,JsonNode h,Instant now) throws Exception {
        var a=readJson(privateFile(path));
        require(a.path("sessionId").equals(h.path("sessionId")),"C8_LAUNCH_SCOPE_MISMATCH");
        for(String key:List.of("commandId","workflowRunId","stepRunId"))require(C8NativeRobotSide.integer(a.path(key))==C8NativeRobotSide.integer(h.path(key)),"C8_LAUNCH_SCOPE_MISMATCH");
        require("LAUNCH_ONCE".equals(a.path("action").asText())&&Instant.parse(a.path("at").asText()).isAfter(now.minusSeconds(10))
                &&!Instant.parse(a.path("at").asText()).isAfter(now),"C8_LAUNCH_APPROVAL_STALE");
    }
    static void awaitLaunch(Config c,JsonNode h,Runnable healthy) throws Exception {
        long until=System.nanoTime()+Duration.ofSeconds(45).toNanos();Path marker=c.state.resolve("request-launch.json");
        while(!Files.exists(marker)){healthy.run();require(System.nanoTime()<until&&Instant.parse(h.path("expiresAt").asText()).isAfter(Instant.now().plusSeconds(40)),"C8_ARM_EXPIRED");Thread.sleep(100);}
        launchApproval(marker,h,Instant.now());
    }
    static void run(Plan plan,String mode) throws Exception {
        var c=new Config(plan.file());
        java.sql.DriverManager.setLoginTimeout(5);
        byte[] approvedBytes=Files.readAllBytes(owned(Path.of(plan.json().path("approvalFile").asText())));
        final String approvalHash=sha(approvedBytes);final Instant approvalExpiry=Instant.parse(C8NativeRobotSide.parse(new String(approvedBytes,java.nio.charset.StandardCharsets.UTF_8)).path("expiresAt").asText());
        Runnable authorized=()->{try{require(approvalExpiry.isAfter(Instant.now().plusSeconds(2))&&approvalHash.equals(sha(Files.readAllBytes(owned(Path.of(plan.json().path("approvalFile").asText()))))),"C8_AUTHORIZATION_EXPIRED_OR_CHANGED");}catch(Exception e){throw new IllegalStateException("C8_AUTHORIZATION_EXPIRED_OR_CHANGED");}};
        try(var db=connect(c)) {
            C8Backend.claim(db);
            if(mode.equals("cancel")){history(c);recover(c,plan.fixture());return;}
            artifacts(c);database(c);unusedWorkflow(db,plan.fixture());
            var channel=new C8SshChannel(plan.launch(),sourceHashes(),new C8Processes.Real());
            channel.verifySourceContract();
            if(mode.equals("preflight")){C7Backend.tls(c);System.out.println("C8_PREFLIGHT_ONLY MQTT_AUTH_AND_SUBACKS_NOT_YET_VERIFIED");return;}
            require(mode.equals("run"),"C8_RUNTIME_MODE");
            // Consumed before a connection/start/create can return ambiguously; never reuse this scope.
            var attempt=C8Attempt.reserve(c.state);ownedAttempt=c.state;attempt.fixture(plan.fixture());
            var session=new C8Session(Clock.systemUTC());var exports=new C8PayloadExports(attempt);var guard=new C8Backend.Guard(session,exports);
            session.authorizationFence(authorized);
            C7Backend.tls(c);
            try(var app=boot(c,plan.fixture(),true,guard)) {
                fixture(app,plan.fixture());var access=http(c,plan.fixture().owner());access.authenticate();
                var backend=new C8Backend(app,guard,plan.fixture(),f->{}).authenticated(access);
                var robot=new C8BoundedLauncher(plan.launch(),channel,exports,Clock.systemUTC(),System::nanoTime);
                var shutdown=new Thread(()->{try{session.close(backend::cancelAndFence);}finally{try{robot.stopAndFence();}catch(Exception ignored){}}},"c8-owned-shutdown");
                Runtime.getRuntime().addShutdownHook(shutdown);
                Throwable executionFailure=null;
                try {
                    var wire=app.getBean(MqttWire.class);long until=System.nanoTime()+Duration.ofSeconds(20).toNanos();
                    while(!wire.ready()){guard.healthy();require(System.nanoTime()<until,"C8_MQTT_AUTH_OR_SUBSCRIPTIONS_UNVERIFIED");Thread.sleep(100);}
                    C8Session.Backend coordinated=new C8Session.Backend(){
                        public JsonNode createQueued(){try{healthy();var h=backend.createQueued();attempt.handoff(h);System.out.println("C8_BACKEND_ARMED "+h.path("commandId")+" "+h.path("workflowRunId")+" "+h.path("stepRunId")+" expiresAt="+h.path("expiresAt").asText());awaitLaunch(c,h,this::healthy);authorized.run();return h;}catch(Exception e){throw new IllegalStateException("C8_ARM_OR_LAUNCH_FAILED");}}
                        public void assertQueued(){authorized.run();backend.assertQueued();}public void start(){authorized.run();backend.start();}public void healthy(){authorized.run();backend.healthy();require(wire.ready(),"C8_MQTT_LOST");}
                        public boolean committed(){return backend.committed();}public void verifyTerminal(){backend.verifyTerminal();}public void cancelAndFence(){backend.cancelAndFence();}
                    };
                    session.run(coordinated,robot,System::nanoTime,()->{try{Thread.sleep(100);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("C8_INTERRUPTED");}});
                    // Independent authenticated canonical GET after confirmed cleanup/transfer; manual Robot acceptance is still pending.
                    guard.healthy();backend.verifyTerminal();
                    write(c.state.resolve("c8-robot-run.json"),C8NativeRobotSide.parse(channel.collected.run()));
                    require(robot.acceptancePending()&&!robot.resultAckPersisted(readJson(c.state.resolve("c8-handoff.json"))),"C8_MANUAL_EVIDENCE_REQUIRED");
                    write(c.state.resolve("c8-manual-evidence-pending.json"),JSON.createObjectNode().put("backendTerminalVerified",true)
                            .put("robotEvidenceVerified",false).put("c8LiveGo",false));
                    attempt.cleanup(true);System.out.println("C8_AWAITING_MANUAL_ACKED_AND_COLLECTOR; NOT_FINAL_PASS");
                }catch(RuntimeException|Error e){executionFailure=e;throw e;}
                finally {cleanup(executionFailure,()->session.close(backend::cancelAndFence),robot::stopAndFence,
                        ()->Runtime.getRuntime().removeShutdownHook(shutdown));}
            }
        }
    }
    static void cleanup(Throwable original,Runnable... actions) {
        Throwable failure=original;
        for(var action:actions)try{action.run();}catch(RuntimeException|Error e){
            if(failure==null)failure=e;
            else if(failure!=e&&Arrays.stream(failure.getSuppressed()).noneMatch(existing->existing==e))failure.addSuppressed(e);
        }
        if(original==null&&failure!=null){if(failure instanceof Error error)throw error;throw (RuntimeException)failure;}
    }
    static String failureCode(Throwable error) {
        String code=error.getMessage();
        return code!=null&&code.matches("C8_[A-Z][A-Z0-9_]{0,127}")?code:"RUNTIME_FAILED_OR_UNVERIFIED";
    }
    static void failureTrace(Throwable error,String relation,int parent,tools.jackson.databind.node.ArrayNode trace,Set<Throwable> seen) {
        if(error==null||trace.size()>=16||!seen.add(error))return;
        int index=trace.size();trace.addObject().put("relation",relation).put("parent",parent).put("code",failureCode(error));
        failureTrace(error.getCause(),"cause",index,trace,seen);
        for(var suppressed:error.getSuppressed())failureTrace(suppressed,"suppressed",index,trace,seen);
    }
    static void recover(Config c,Fixture f) throws Exception {
        require(Files.exists(c.state.resolve("c8-attempt.json")),"C8_RECOVERY_SCOPE_REQUIRED");
        var scope=readJson(privateFile(c.state.resolve("c8-scope.json")));
        require(scope.path("workflowId").asLong()==f.workflow()&&scope.path("robotDatabaseId").asLong()==f.robot()&&scope.path("ownerAccountId").asLong()==f.owner(),"C8_RECOVERY_SCOPE_MISMATCH");
        var session=new C8Session(Clock.systemUTC());var guard=new C8Backend.Guard(session);
        try(var app=boot(c,f,false,guard)) {new C8Backend(app,guard,f,x->{}).authenticated(http(c,f.owner())).cancelAndFence();}
        write(c.state.resolve("c8-cleanup.json"),JSON.createObjectNode().put("state","BACKEND_FENCED_ROBOT_UNVERIFIED"));
    }
    public static void main(String[] args) {
        Plan selected=null;
        try {
            if(args.length==1&&"fingerprint".equals(args[0])){System.out.println(fingerprint());return;}
            require(args.length==3&&Set.of("preflight","run","cancel").contains(args[0])&&"--live-approved".equals(args[1]),"C8_EXPLICIT_ACTIVATION_REQUIRED");
            selected=plan(Path.of(args[2]),true);run(selected,args[0]);
        }catch(Throwable e){
            String code=failureCode(e);
            if(selected!=null&&ownedAttempt!=null)try{failure(ownedAttempt,e);}catch(Exception ignored){}
            System.err.println("C8_BACKEND_NO_GO "+code+"; preserve private attempt evidence; no automatic retry");System.exit(2);
        }
    }
    static void failure(Path state,String code,int suppressed) throws Exception {
        failure(state,code,suppressed,null);
    }
    static void failure(Path state,Throwable error) throws Exception {
        failure(state,failureCode(error),error.getSuppressed().length,error);
    }
    private static void failure(Path state,String code,int suppressed,Throwable error) throws Exception {
        Path path=state.resolve("c8-runtime-failure.json");
        Files.createFile(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        var evidence=JSON.createObjectNode().put("primary",code).put("suppressedCleanupFailures",suppressed).put("outcome","UNVERIFIED");
        if(error!=null)failureTrace(error,"primary",-1,evidence.putArray("failureCodes"),Collections.newSetFromMap(new IdentityHashMap<>()));
        write(path,evidence);
    }
}
