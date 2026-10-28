package com.hsmibot.c7;

import com.hsmibot.HsmibotApplication;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.workflow.mqtt.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.env.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.aopalliance.intercept.MethodInterceptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.*;
import static com.hsmibot.c7.C7Support.*;

/** Uses the real application and its only MQTT transport. Never included in the production JAR. */
public final class C7Backend {
    public static void main(String[] args) {
        try {
            require(args.length==2,"USAGE_C7_MODE_CONFIG_PATH");var cfg=new Config(Path.of(args[1]));
            switch(args[0]) {
                case "inspect" -> System.out.println(inspect(cfg).toPrettyString());
                case "stamp" -> {offlineStamp(cfg);System.out.println("OFFLINE_PREREQUISITES_PASSED");}
                case "check" -> {liveGate(cfg);System.out.println("ARTIFACTS_READY_ONLY_TLS_AND_MQTT_NOT_CONNECTED");}
                case "run" -> run(cfg);
                case "cancel" -> recover(cfg);
                case "fenced" -> {C7History.fenced(cfg);System.out.println("C7_ATTEMPT_FENCED");}
                default -> throw new IllegalStateException("UNKNOWN_MODE");
            }
        } catch(Throwable e) {
            // Never print exception causes, configuration, request headers or private file contents.
            String code=e instanceof IllegalStateException&&e.getMessage()!=null&&e.getMessage().matches("[A-Z0-9_]+")?e.getMessage():"C7_CHECK_FAILED";
            System.err.println("NO_GO "+code);System.exit(1);
        }
    }
    static Map<String,Object> application(Config c,Fixture f,boolean enabled) throws Exception {
        var credentials=enabled?readJson(privateFile(c.path("credentialFile"))):JSON.createObjectNode();
        var bootstrap=properties(c.path("bootstrapProperties"));var p=new HashMap<String,Object>();
        p.put("spring.config.import","");p.put("spring.profiles.active","c7-live");
        p.put("spring.datasource.url",URL);p.put("spring.datasource.username",c.db.getProperty("DB_USERNAME"));p.put("spring.datasource.password",c.db.getProperty("DB_PASSWORD"));
        p.put("spring.datasource.driver-class-name","org.postgresql.Driver");p.put("spring.jpa.database-platform","org.hibernate.dialect.PostgreSQLDialect");
        p.put("spring.flyway.enabled",false);p.put("spring.jpa.hibernate.ddl-auto","validate");p.put("server.address","127.0.0.1");p.put("server.port",c.port());
        p.put("app.robot.mqtt.enabled",enabled);p.put("app.robot.mqtt.robot-database-id",f.robot());p.put("app.robot.mqtt.uri",URI);
        p.put("app.robot.mqtt.username",credentials.path("username").asText());p.put("app.robot.mqtt.password",credentials.path("password").asText());
        p.put("app.robot.mqtt.client-id","hsmibot-backend-c7");p.put("app.robot.mqtt.topic-prefix",PREFIX.substring(0,PREFIX.length()-1));p.put("app.robot.mqtt.retry-seconds",5);
        for(String key:List.of("JWT_SECRET","EMAIL_OTP_SECRET","HSMIBOT_ADMIN_EMAIL","HSMIBOT_ADMIN_PASSWORD")) {
            require(bootstrap.getProperty(key)!=null&&!bootstrap.getProperty(key).isBlank(),"MISSING_BOOTSTRAP_SECRET");p.put(key,bootstrap.getProperty(key));
        }
        p.put("app.auth.jwt-secret",bootstrap.getProperty("JWT_SECRET"));p.put("app.identity.otp-secret",bootstrap.getProperty("EMAIL_OTP_SECRET"));
        p.put("app.auth.allow-account-header",false);p.put("app.auth.cookie-secure",false);
        p.put("app.workflow.recovery-enabled",false);p.put("app.schedule.enabled",false);p.put("app.face.cleanup-enabled",false);p.put("app.mapping.cleanup-enabled",false);
        p.put("app.supabase.url","");p.put("app.supabase.service-role-key","");p.put("supabase.url","");p.put("supabase.secret-key","");
        p.put("logging.level.root","WARN");p.put("spring.main.banner-mode","off");p.put("spring.main.log-startup-info",false);
        p.put("app.identity.mail-from","c7@example.test");return p;
    }
    static void tls(Config c) throws Exception {
        System.setProperty("javax.net.ssl.trustStore",privateFile(c.path("trustStore")).toString());
        System.setProperty("javax.net.ssl.trustStoreType","PKCS12");
        System.setProperty("javax.net.ssl.trustStorePassword",Files.readString(privateFile(c.path("trustStorePasswordFile"))).stripTrailing());
        try(var socket=(SSLSocket)SSLSocketFactory.getDefault().createSocket()) {
            socket.connect(new InetSocketAddress("hsmibot.tailefcec3.ts.net",8883),5000);socket.setSoTimeout(5000);
            var params=socket.getSSLParameters();params.setEndpointIdentificationAlgorithm("HTTPS");socket.setSSLParameters(params);socket.startHandshake();
        }
    }
    static Object preserveHistoricalEvents(Object bean) {
        if(!(bean instanceof com.hsmibot.workflow.service.WorkflowEventPublisher))return bean;
        var proxy=new ProxyFactory(bean);proxy.setProxyTargetClass(true);
        proxy.addAdvice((MethodInterceptor)call->call.getMethod().getName().equals("publishPending")?null:call.proceed());
        return proxy.getProxy();
    }
    static org.springframework.context.ConfigurableApplicationContext boot(Config c,Fixture f,boolean enabled,Probe probe) throws Exception {
        var env=new StandardEnvironment();env.getPropertySources().addFirst(new MapPropertySource("c7-guarded",application(c,f,enabled)));
        var builder=new SpringApplicationBuilder(HsmibotApplication.class).environment(env).profiles("c7-live");
        if(c.n.path("previousAttempts").size()>0)builder.initializers(ctx->ctx.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor(){
            @Override public Object postProcessAfterInitialization(Object bean,String name){return preserveHistoricalEvents(bean);}
        }));
        if(probe!=null)builder.initializers(ctx->ctx.getBeanFactory().addBeanPostProcessor(probe));
        builder.application().setRegisterShutdownHook(false);return builder.run();
    }
    static void cancel(org.springframework.context.ApplicationContext app,Config c,Fixture f) throws Exception {
        for(long id:scopedRuns(c,f))app.getBean(com.hsmibot.workflow.service.WorkflowRunService.class).cancel(f.owner(),id);
        try(var db=connect(c);var s=db.prepareStatement("select count(*) from gateway_command g join step_run s on s.step_run_id=g.step_run_id join task_run t on t.task_run_id=s.task_run_id join workflow_run r on r.run_id=t.workflow_run_id where r.workflow_id=? and g.status in ('QUEUED','DELIVERED')")) {
            db.setReadOnly(true);s.setLong(1,f.workflow());try(var r=s.executeQuery()){require(r.next()&&r.getLong(1)==0,"CLEANUP_NOT_COMMITTED");}
        }
    }
    static void recover(Config c) throws Exception {
        inspect(c);var attempt=readJson(privateFile(c.state.resolve("attempt.json")));var f=fixtureFrom(attempt);
        try(var lock=connect(c);var statement=lock.createStatement();var r=statement.executeQuery("select pg_try_advisory_lock(70820261024)")) {
            require(r.next()&&r.getBoolean(1),"ANOTHER_C7_BACKEND");
            try(var app=boot(c,f,false,null)){cancel(app,c,f);}
            write(c.state.resolve("cleanup.json"),JSON.createObjectNode().put("state","CANCELED_OR_ALREADY_TERMINAL").put("at",Instant.now().toString()));
        }
    }
    static Fixture fixtureFrom(JsonNode n) {
        var f=new Fixture(n.path("ownerAccountId").asLong(),n.path("robotDatabaseId").asLong(),n.path("workflowId").asLong());
        require(f.owner()>0&&f.robot()>0&&f.workflow()>0,"MISSING_FIXTURE_SCOPE_REVIEW_REQUIRED");return f;
    }
    static String expectedCommand(org.springframework.context.ApplicationContext app,long id) {
        var transaction=new org.springframework.transaction.support.TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class));transaction.setReadOnly(true);
        return transaction.execute(status->app.getBean(MqttContract.class).command(app.getBean(com.hsmibot.workflow.repository.GatewayCommandRepository.class).findById(id).orElseThrow()));
    }
    static void run(Config c) throws Exception {
        liveGate(c); // artifact-only prerequisites; Mock will be started only after committed IDs exist
        Path once=c.state.resolve("attempt.json");Files.createFile(once,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        write(once,JSON.createObjectNode().put("state","RESERVED").put("at",Instant.now().toString()));
        Path pid=c.state.resolve("backend.pid");Files.createFile(pid,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));Files.writeString(pid,Long.toString(ProcessHandle.current().pid()));
        try {
        try(var lock=connect(c);var s=lock.createStatement();var r=s.executeQuery("select pg_try_advisory_lock(70820261024)")) {
            require(r.next()&&r.getBoolean(1),"ANOTHER_C7_BACKEND");requireEmptyRuntime(c);tls(c);
            Fixture f;
            // A short MQTT-disabled context provisions ORM fixtures through existing services/repositories.
            try(var setup=boot(c,new Fixture(0,0,0),false,null)){f=C7Fixtures.create(setup);}
            var attempt=JSON.createObjectNode().put("state","FIXTURE_CREATED").put("ownerAccountId",f.owner()).put("robotDatabaseId",f.robot()).put("workflowId",f.workflow());write(once,attempt);
            var observer=new Probe(c);var phases=observer.phases;
            try(var app=boot(c,f,true,observer)) {
                Runnable cleanup=()->phases.close(()->{try {cancel(app,c,f);write(c.state.resolve("cleanup.json"),JSON.createObjectNode().put("state","CANCELED_OR_ALREADY_TERMINAL"));}catch(Exception e){try{write(c.state.resolve("cleanup.json"),JSON.createObjectNode().put("state","CLEANUP_REQUIRED"));}catch(Exception ignored){}throw new IllegalStateException("CLEANUP_REQUIRED",e);}});
                Thread shutdown=new Thread(()->{try{cleanup.run();}finally{app.close();}},"c7-cancel-before-close");Runtime.getRuntime().addShutdownHook(shutdown);
                try {
                    var wire=app.getBean(MqttWire.class);long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
                    while(!wire.ready()){observer.healthy();require(System.nanoTime()<deadline,"MQTT_NOT_READY_TLS_OR_CREDENTIALS");Thread.sleep(100);}
                    String token=app.getBean(JwtService.class).issue(f.owner());var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
                    // Persist fixture scope before the one and only create request, including ambiguous responses.
                    var created=http(client,c,token,"POST","/api/workflows/"+f.workflow()+"/runs","{\"robotId\":"+f.robot()+"}");
                    observer.run=created.path("runId").asLong();observer.step=created.path("tasks").get(0).path("steps").get(0).path("stepRunId").asLong();
                    var handoff=handoff(c,f,observer.run,observer.step);observer.command=handoff.path("commandId").asLong();
                    handoff.set("command",JSON.readTree(expectedCommand(app,observer.command)));phases.queued(handoff);
                    write(c.state.resolve("dispatch.json"),handoff);write(once,attempt.put("state","WAITING_FOR_MOCK").put("workflowRunId",observer.run).put("stepRunId",observer.step).put("commandId",observer.command));
                    var ready=C7Phases.awaitReady(()->{try{return Files.exists(c.path("mockReadyFile"))?readJson(privateFile(c.path("mockReadyFile"))):null;}catch(Exception e){throw new IllegalStateException("INVALID_READINESS_ARTIFACT",e);}},
                            System::nanoTime,()->{try{Thread.sleep(100);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("C7_INTERRUPTED");}},observer::healthy,java.util.concurrent.TimeUnit.SECONDS.toNanos(75));
                    // Recheck the committed QUEUED/attempts=0 invariants immediately before the production start API.
                    handoff(c,f,observer.run,observer.step);
                    phases.start(ready,Instant.now(),()->{try{http(client,c,token,"POST","/api/workflow-runs/"+observer.run+"/start",null);}catch(Exception e){throw new IllegalStateException("START_FAILED",e);}});
                    write(once,attempt.put("state","RUNNING"));deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(45);
                    while(observer.beforeAck.get()==null||!Files.isRegularFile(c.path("mockEvidenceFile"))) {
                        observer.healthy();require(System.nanoTime()<deadline,"MISSING_DATABASE_ACK_OR_MOCK_EVIDENCE");Thread.sleep(100);
                    }
                    observer.healthy();var proof=readJson(privateFile(c.path("mockEvidenceFile")));verifyMock(proof,observer);
                    require(JSON.readTree(expectedCommand(app,observer.command)).equals(proof.path("messages").get(0).path("payload")),"MOCK_COMMAND_DIFFERS_FROM_COMMITTED_COMMAND");
                    require("SUCCEEDED".equals(http(client,c,token,"GET","/api/workflow-runs/"+observer.run,null).path("status").asText()),"HTTP_RESULT_NOT_SUCCEEDED");
                    Thread.sleep(6000);observer.healthy();var db=committed(c,observer.run,observer.step,observer.command);
                    write(c.state.resolve("go-evidence.json"),db.put("outcome","GO").put("brokerUri",URI).put("at",Instant.now().toString()).set("mock",proof));
                    phases.succeeded();write(once,attempt.put("state","SUCCEEDED"));System.out.println("GO workflowRunId="+observer.run+" stepRunId="+observer.step+" commandId="+observer.command);
                } finally {
                    try{cleanup.run();}finally{Runtime.getRuntime().removeShutdownHook(shutdown);}
                }
            }
        }
        }finally{Files.deleteIfExists(pid);}
    }
    static JsonNode http(HttpClient client,Config c,String token,String method,String path,String body) throws Exception {
        var request=HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+c.port()+path)).timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+token);
        if(body!=null)request.header("Content-Type","application/json");
        var response=client.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        require(response.statusCode()==200,"HTTP_TRIGGER_REJECTED");return JSON.readTree(response.body()).path("data");
    }
    static void ids(JsonNode n,long run,long step,long command) {
        require("hsmibot".equals(n.path("robotId").asText())&&n.path("schemaVersion").asInt()==1&&n.path("workflowRunId").asLong()==run&&n.path("stepRunId").asLong()==step&&n.path("commandId").asLong()==command,"WIRE_ID_MISMATCH");
    }
    static void verifyMock(JsonNode proof,Probe probe) {
        ids(proof,probe.run,probe.step,probe.command);
        require(URI.equals(proof.path("brokerUri").asText())&&proof.path("executionCount").asInt()==1&&proof.path("waitElapsedMillis").asLong()>=1000,"MOCK_EXECUTION_NOT_EXACTLY_ONE_WAIT");
        var messages=proof.path("messages");require(messages.isArray()&&messages.size()==4,"UNEXPECTED_MOCK_MESSAGES");
        String[] suffix={"commands","command-acks","step-results","result-acks"};String[] types={"COMMAND","COMMAND_ACK","STEP_RESULT","RESULT_ACK"};
        for(int i=0;i<4;i++) {
            var message=messages.get(i);var n=message.path("payload");ids(n,probe.run,probe.step,probe.command);
            require((PREFIX+suffix[i]).equals(message.path("topic").asText())&&message.path("qos").asInt()==1&&message.path("retain").isBoolean()&&!message.path("retain").asBoolean()&&types[i].equals(n.path("type").asText()),"MOCK_WIRE_CONTRACT_MISMATCH");
        }
        require(probe.inbound.size()==2&&probe.inbound.get(0).equals(messages.get(1).path("payload"))&&probe.inbound.get(1).equals(messages.get(2).path("payload")),"MOCK_INBOUND_DIFFERS_FROM_BACKEND");
        require(probe.ack!=null&&probe.ack.equals(messages.get(3).path("payload")),"MOCK_ACK_DIFFERS_FROM_BACKEND");
        var cmd=messages.get(0).path("payload");require("CONDITION".equals(cmd.path("stepType").asText())&&"WAIT".equals(cmd.path("action").asText())&&cmd.path("input").toString().equals("{\"duration_seconds\":1}"),"UNEXPECTED_ACTION");
        require("RECEIVED".equals(messages.get(1).path("payload").path("status").asText())&&"SUCCEEDED".equals(messages.get(2).path("payload").path("status").asText())&&"ACCEPTED".equals(messages.get(3).path("payload").path("status").asText()),"MOCK_CHAIN_NOT_SUCCESSFUL");
    }
    /** Observer around the existing transactional inbox. The supplied wire still delegates to Paho. */
    static final class Probe implements BeanPostProcessor {
        final C7Phases phases=new C7Phases();
        final Config config;volatile long run,step,command;volatile JsonNode ack;
        final AtomicReference<String> failure=new AtomicReference<>();final AtomicReference<JsonNode> beforeAck=new AtomicReference<>();
        final List<JsonNode> inbound=new CopyOnWriteArrayList<>();
        Probe(Config config){this.config=config;}
        void healthy(){require(failure.get()==null,"UNEXPECTED_MQTT_OR_ACK_FAILURE");}
        @Override public Object postProcessAfterInitialization(Object bean,String name) {
            if(bean instanceof MqttWire) {
                var wireProxy=new ProxyFactory(bean);wireProxy.setProxyTargetClass(true);
                wireProxy.addAdvice((MethodInterceptor)call->{
                    if(call.getMethod().getName().equals("publish")&&(PREFIX+"commands").equals(call.getArguments()[0])) {
                        try{phases.publication();return call.proceed();}
                        catch(Throwable e){failure.set("PUBLICATION_FAILED");throw e;}
                    }
                    return call.proceed();
                });return wireProxy.getProxy();
            }
            if(!(bean instanceof MqttInbound))return bean;
            var proxy=new ProxyFactory(bean);proxy.setProxyTargetClass(true);
            proxy.addAdvice((MethodInterceptor)call->{
                if(!call.getMethod().getName().equals("accept"))return call.proceed();
                try {
                    Object[] a=call.getArguments();String topic=(String)a[0];byte[] payload=(byte[])a[1];
                    phases.publication();require(run>0&&((PREFIX+"command-acks").equals(topic)||(PREFIX+"step-results").equals(topic)),"UNEXPECTED_INBOUND_TOPIC_OR_TIME");
                    var n=JSON.readTree(payload);long id=n.path("commandId").asLong();require(id>0&&(command==0||command==id),"UNEXPECTED_COMMAND");command=id;ids(n,run,step,id);
                    require(!(Boolean)a[2]&&(Integer)a[3]==1,"INVALID_MQTT_FLAGS");inbound.add(n);
                    var original=(MqttWire)a[4];a[4]=new MqttWire(){
                        public boolean ready(){return original.ready();}
                        public void publish(String t,String p,long expiry){
                            try {
                                require((PREFIX+"result-acks").equals(t),"UNEXPECTED_ACK_TOPIC");ack=JSON.readTree(p);ids(ack,run,step,command);
                                require(!TransactionSynchronizationManager.isActualTransactionActive(),"ACK_BEFORE_TRANSACTION_END");
                                var snapshot=committed(config,run,step,command);require(beforeAck.compareAndSet(null,snapshot),"DUPLICATE_RESULT_ACK");
                                write(config.state.resolve("db-before-result-ack.json"),snapshot.set("inbound",JSON.valueToTree(inbound)));
                                original.publish(t,p,expiry);
                            }catch(Exception e){failure.set("ACK_FAILED");throw new IllegalStateException("ACK_FAILED");}
                        }};
                    return call.proceed();
                }catch(Throwable e){failure.set("INBOUND_FAILED");throw e;}
            });return proxy.getProxy();
        }
    }
}
