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
                default -> throw new IllegalStateException("UNKNOWN_MODE");
            }
        } catch(Throwable e) {
            // Never print exception causes, configuration, request headers or private file contents.
            String code=e instanceof IllegalStateException&&e.getMessage()!=null&&e.getMessage().matches("[A-Z0-9_]+")?e.getMessage():"C7_CHECK_FAILED";
            System.err.println("NO_GO "+code);System.exit(1);
        }
    }
    static Map<String,Object> application(Config c,Fixture f) throws Exception {
        var credentials=readJson(privateFile(c.path("credentialFile")));
        var bootstrap=properties(c.path("bootstrapProperties"));var p=new HashMap<String,Object>();
        p.put("spring.config.import","");p.put("spring.profiles.active","c7-live");
        p.put("spring.datasource.url",URL);p.put("spring.datasource.username",c.db.getProperty("DB_USERNAME"));p.put("spring.datasource.password",c.db.getProperty("DB_PASSWORD"));
        p.put("spring.datasource.driver-class-name","org.postgresql.Driver");p.put("spring.jpa.database-platform","org.hibernate.dialect.PostgreSQLDialect");
        p.put("spring.flyway.enabled",false);p.put("spring.jpa.hibernate.ddl-auto","validate");p.put("server.address","127.0.0.1");p.put("server.port",c.port());
        p.put("app.robot.mqtt.enabled",true);p.put("app.robot.mqtt.robot-database-id",f.robot());p.put("app.robot.mqtt.uri",URI);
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
    static void run(Config c) throws Exception {
        liveGate(c); // no socket/application/fixture before all artifact + offline + Mock gates
        Path once=c.state.resolve("attempt.json");require(!Files.exists(once),"C7_ALREADY_ATTEMPTED_REVIEW_REQUIRED");Files.createFile(once,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        write(once,JSON.createObjectNode().put("state","RESERVED").put("at",Instant.now().toString()));
        try(var lock=connect(c);var s=lock.createStatement();var r=s.executeQuery("select pg_try_advisory_lock(70820261024)")) {
            require(r.next()&&r.getBoolean(1),"ANOTHER_C7_BACKEND");tls(c);
            // Production admin/JWT secrets are checked before fixture provisioning.
            properties(c.path("bootstrapProperties"));var fixture=fixture(c);var observer=new Probe(c);
            var env=new StandardEnvironment();env.getPropertySources().addFirst(new MapPropertySource("c7-guarded",application(c,fixture)));
            Path pid=c.state.resolve("backend.pid");Files.createFile(pid,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));Files.writeString(pid,Long.toString(ProcessHandle.current().pid()));
            try(var app=new SpringApplicationBuilder(HsmibotApplication.class).environment(env).profiles("c7-live")
                    .initializers(context->context.getBeanFactory().addBeanPostProcessor(observer)).run()) {
                var wire=app.getBean(MqttWire.class);long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
                while(!wire.ready()){observer.healthy();require(System.nanoTime()<deadline,"MQTT_NOT_READY_TLS_OR_CREDENTIALS");Thread.sleep(100);}
                observer.healthy();String token=app.getBean(JwtService.class).issue(fixture.owner());
                var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
                JsonNode created=http(client,c,token,"POST","/api/workflows/"+fixture.workflow()+"/runs","{\"robotId\":"+fixture.robot()+"}");
                observer.run=created.path("runId").asLong();observer.step=created.path("tasks").get(0).path("steps").get(0).path("stepRunId").asLong();
                require(observer.run>0&&observer.step>0,"INVALID_CREATED_RUN");
                write(once,JSON.createObjectNode().put("state","RUN_CREATED").put("workflowRunId",observer.run).put("stepRunId",observer.step));
                http(client,c,token,"POST","/api/workflow-runs/"+observer.run+"/start",null);
                deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(45);
                while(observer.beforeAck.get()==null||!Files.isRegularFile(c.path("mockEvidenceFile"))) {
                    observer.healthy();require(System.nanoTime()<deadline,"MISSING_DATABASE_ACK_OR_MOCK_EVIDENCE");Thread.sleep(100);
                }
                observer.healthy();var proof=readJson(privateFile(c.path("mockEvidenceFile")));verifyMock(proof,observer);
                var transaction=new org.springframework.transaction.support.TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class));transaction.setReadOnly(true);
                String expectedCommand=transaction.execute(status->app.getBean(MqttContract.class).command(app.getBean(com.hsmibot.workflow.repository.GatewayCommandRepository.class).findById(observer.command).orElseThrow()));
                require(JSON.readTree(expectedCommand).equals(proof.path("messages").get(0).path("payload")),"MOCK_COMMAND_DIFFERS_FROM_COMMITTED_COMMAND");
                JsonNode view=http(client,c,token,"GET","/api/workflow-runs/"+observer.run,null);
                require("SUCCEEDED".equals(view.path("status").asText()),"HTTP_RESULT_NOT_SUCCEEDED");
                Thread.sleep(6000);observer.healthy(); // one retry interval: no further command or execution
                var db=committed(c,observer.run,observer.step,observer.command);
                write(c.state.resolve("go-evidence.json"),db.put("outcome","GO").put("brokerUri",URI).put("at",Instant.now().toString()).set("mock",proof));
                write(once,JSON.createObjectNode().put("state","SUCCEEDED").put("workflowRunId",observer.run).put("stepRunId",observer.step).put("commandId",observer.command));
                System.out.println("GO workflowRunId="+observer.run+" stepRunId="+observer.step+" commandId="+observer.command);
            } finally {Files.deleteIfExists(pid);}
        }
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
        final Config config;volatile long run,step,command;volatile JsonNode ack;
        final AtomicReference<String> failure=new AtomicReference<>();final AtomicReference<JsonNode> beforeAck=new AtomicReference<>();
        final List<JsonNode> inbound=new CopyOnWriteArrayList<>();
        Probe(Config config){this.config=config;}
        void healthy(){require(failure.get()==null,"UNEXPECTED_MQTT_OR_ACK_FAILURE");}
        @Override public Object postProcessAfterInitialization(Object bean,String name) {
            if(!(bean instanceof MqttInbound))return bean;
            var proxy=new ProxyFactory(bean);proxy.setProxyTargetClass(true);
            proxy.addAdvice((MethodInterceptor)call->{
                if(!call.getMethod().getName().equals("accept"))return call.proceed();
                try {
                    Object[] a=call.getArguments();String topic=(String)a[0];byte[] payload=(byte[])a[1];
                    require(run>0&&((PREFIX+"command-acks").equals(topic)||(PREFIX+"step-results").equals(topic)),"UNEXPECTED_INBOUND_TOPIC_OR_TIME");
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
