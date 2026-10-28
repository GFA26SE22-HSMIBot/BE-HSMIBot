package com.hsmibot.c7;

import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.WorkflowRunService;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static com.hsmibot.c7.C7Support.*;

/** Test-scope Backend port. Shares C7 fixtures and production run/outbox/inbox services. */
final class C8Backend implements C8Session.Backend {
    private final ApplicationContext app;
    private final Guard guard;
    private final java.util.function.Consumer<Fixture> recordScope;
    private Fixture fixture;
    private boolean createAttempted;
    private long run,step,command;
    /** Runtime supplies authenticated HTTP; existing in-process regression uses production services. */
    interface RunAccess {
        JsonNode create(Fixture fixture);
        void start(long run);
        JsonNode get(long run);
        void cancel(long run);
    }
    private RunAccess access;
    C8Backend authenticated(RunAccess access){require(this.access==null,"C8_ACCESS_ALREADY_BOUND");this.access=Objects.requireNonNull(access);return this;}
    C8Backend(ApplicationContext app,Guard guard){this(app,guard,f->{});}
    C8Backend(ApplicationContext app,Guard guard,java.util.function.Consumer<Fixture> recordScope){
        this(app,guard,null,recordScope);
    }
    C8Backend(ApplicationContext app,Guard guard,Fixture preparedFixture,java.util.function.Consumer<Fixture> recordScope){
        this.app=app;this.guard=guard;this.fixture=preparedFixture;this.recordScope=recordScope;
    }
    public JsonNode createQueued() {
        require(!createAttempted,"C8_FIXTURE_ALREADY_CREATED");createAttempted=true;
        require(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),"C8_AMBIENT_TRANSACTION");
        if(access!=null) {
            require(fixture!=null,"C8_PROVISIONED_FIXTURE_REQUIRED");recordScope.accept(fixture);
            // HTTP owns its transaction. Never surround a remote create with a caller transaction.
            var created=access.create(fixture);run=created.path("runId").asLong();
            require(created.path("tasks").size()==1&&created.path("tasks").get(0).path("steps").size()==1,"C8_ONE_STEP_REQUIRED");
            step=created.path("tasks").get(0).path("steps").get(0).path("stepRunId").asLong();
            command=app.getBean(GatewayCommandRepository.class).findByStepRunStepRunId(step).orElseThrow().getCommandId();
            return bind(scope());
        }
        // Newly provisioned fixture and queued run share one transaction; prepared fixtures are retained.
        JsonNode h=new TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class)).execute(tx->{
            boolean provision=fixture==null;
            if(provision)require(app.getBeansOfType(MqttWire.class).isEmpty(),"C8_PROVISION_REQUIRES_DISABLED_WIRE");
            var f=provision?C7Fixtures.create(app):fixture;fixture=f;recordScope.accept(f);
            var settings=app.getBean(MqttSettings.class);
            if(provision)settings.setRobotDatabaseId(f.robot());
            require(Objects.equals(settings.getRobotDatabaseId(),f.robot()),"C8_ROBOT_MAPPING_MISMATCH");
            require(settings.isEnabled(),"C8_MQTT_OWNERSHIP_REQUIRED");
            var created=app.getBean(WorkflowRunService.class).create(f.owner(),f.workflow(),
                    new com.hsmibot.workflow.dto.WorkflowRunDtos.Create(f.robot()));
            run=created.runId();step=created.tasks().getFirst().steps().getFirst().stepRunId();
            command=app.getBean(GatewayCommandRepository.class).findByStepRunStepRunId(step).orElseThrow().getCommandId();
            return scope();
        });
        return bind(h);
    }
    private JsonNode bind(JsonNode h) {
        C8Session.validateCommand(h);assertQueued();
        if(guard.exports!=null)guard.exports.bind(h);
        guard.command=command;return h; // committed IDs only; scheduler sees no scope before commit
    }
    JsonNode scope() {
        var tx=new TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class));tx.setReadOnly(true);
        return tx.execute(status->{
            var c=app.getBean(GatewayCommandRepository.class).findById(command).orElseThrow();
            return JSON.createObjectNode().put("schemaVersion",1).put("robotId","hsmibot").put("brokerUri",URI)
                    .put("sessionId",UUID.randomUUID().toString()).put("at",java.time.Instant.now().toString())
                    .put("commandId",command).put("workflowRunId",run).put("stepRunId",step)
                    .put("ownerAccountId",fixture.owner()).put("robotDatabaseId",fixture.robot()).put("workflowId",fixture.workflow())
                    .put("expiresAt",c.getExpiresAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toString())
                    .set("command",JSON.readTree(app.getBean(MqttContract.class).command(c)));
        });
    }
    public void assertQueued() {
        var tx=new TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class));tx.setReadOnly(true);
        tx.executeWithoutResult(status->{
            var c=app.getBean(GatewayCommandRepository.class).findById(command).orElseThrow();
            require("MQTT".equals(c.getTransport())&&"QUEUED".equals(c.getStatus())&&c.getAttempts()==0
                    &&"QUEUED".equals(c.getStepRun().getStatus())&&"QUEUED".equals(c.getStepRun().getTaskRun().getWorkflowRun().getStatus()),"C8_NOT_COMMITTED_UNSENT");
        });
    }
    public void start(){if(access!=null)access.start(run);else app.getBean(WorkflowRunService.class).start(fixture.owner(),run);}
    public void healthy() {guard.healthy();} // Native process/connection/lease health also belongs to the real binding.
    public boolean committed() {
        if(command==0)return false;
        var tx=new TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class));tx.setReadOnly(true);
        return Boolean.TRUE.equals(tx.execute(status->{
            var c=app.getBean(GatewayCommandRepository.class).findById(command).orElseThrow();
            var s=c.getStepRun();var t=s.getTaskRun();
            if(!"ACKED".equals(c.getStatus()))return false;
            require(c.getAttempts()==1&&"SUCCEEDED".equals(s.getStatus())&&"SUCCEEDED".equals(t.getStatus())
                    &&"SUCCEEDED".equals(t.getWorkflowRun().getStatus())&&JSON.readTree(s.getOutputData()).equals(JSON.readTree("{\"duration_seconds\":1}"))
                    &&app.getBean(GatewayMessageRepository.class).findByMessageId("mqtt:received:"+command).isPresent()
                    &&app.getBean(GatewayMessageRepository.class).findByMessageId("mqtt:result:"+command).isPresent(),"C8_RESULT_NOT_COMMITTED");
            return true;
        }));
    }
    public void verifyTerminal() {
        if(access!=null) {
            var view=access.get(run);
            require(view.path("runId").asLong()==run&&"SUCCEEDED".equals(view.path("status").asText())
                    &&view.path("tasks").size()==1&&"SUCCEEDED".equals(view.path("tasks").get(0).path("status").asText())
                    &&view.path("tasks").get(0).path("steps").size()==1
                    &&view.path("tasks").get(0).path("steps").get(0).path("stepRunId").asLong()==step
                    &&"SUCCEEDED".equals(view.path("tasks").get(0).path("steps").get(0).path("status").asText()),"C8_CANONICAL_TERMINAL_GET_FAILED");
            return;
        }
        // Same authorized canonical query as GET /api/workflow-runs/{runId}, independent of Robot evidence.
        var view=app.getBean(WorkflowRunService.class).get(fixture.owner(),run);
        require(view.runId()==run&&"SUCCEEDED".equals(view.status())&&view.tasks().size()==1
                &&"SUCCEEDED".equals(view.tasks().getFirst().status())&&view.tasks().getFirst().steps().size()==1
                &&view.tasks().getFirst().steps().getFirst().stepRunId()==step
                &&"SUCCEEDED".equals(view.tasks().getFirst().steps().getFirst().status()),"C8_CANONICAL_TERMINAL_GET_FAILED");
    }
    public void cancelAndFence() {
        if(fixture==null)return;
        if(access!=null) {
            var scoped=app.getBean(WorkflowRunRepository.class).findAll().stream().filter(r->Objects.equals(r.getWorkflow().getWorkflowId(),fixture.workflow())).toList();
            require(scoped.size()<=1,"C8_AMBIGUOUS_RUN_SCOPE");
            for(var r:scoped)access.cancel(r.getRunId());
            if(command>0)app.getBean(GatewayCommandRepository.class).findById(command).ifPresent(c->require(!Set.of("QUEUED","DELIVERED").contains(c.getStatus()),"C8_CLEANUP_REQUIRED"));
            return;
        }
        // Resolve by unique workflow fixture even if create/start returned an ambiguous response.
        new TransactionTemplate(app.getBean(org.springframework.transaction.PlatformTransactionManager.class)).executeWithoutResult(tx->{
            var runs=app.getBean(WorkflowRunRepository.class).findAll().stream()
                    .filter(r->Objects.equals(r.getWorkflow().getWorkflowId(),fixture.workflow())).toList();
            require(runs.size()<=1,"C8_AMBIGUOUS_RUN_SCOPE");
            for(var r:runs)app.getBean(WorkflowRunService.class).cancel(fixture.owner(),r.getRunId());
            if(command>0)app.getBean(GatewayCommandRepository.class).findById(command).ifPresent(c->
                    require(!Set.of("QUEUED","DELIVERED").contains(c.getStatus()),"C8_CLEANUP_REQUIRED"));
        });
    }
    /** Same canonical DB/sequence namespace and lock as C7; caller holds connection until shutdown. */
    static void claim(Connection db) throws Exception {
        try(var s=db.createStatement();var r=s.executeQuery("select pg_try_advisory_lock(70820261024)")) {
            require(r.next()&&r.getBoolean(1),"C8_ANOTHER_BACKEND");
        }
    }
    /** Install BEFORE MQTT-enabled application startup. Scope all scheduler/inbox work to this run. */
    static final class Guard implements BeanPostProcessor {
        final C8Session session;
        final AtomicReference<String> failure=new AtomicReference<>();
        final C8PayloadExports exports;
        final ThreadLocal<JsonNode> receiving=new ThreadLocal<>();
        volatile long command;
        Guard(C8Session session){this(session,null);}
        Guard(C8Session session,C8PayloadExports exports){this.session=session;this.exports=exports;}
        void healthy(){require(failure.get()==null,"C8_BACKEND_GUARD_FAILED");}
        @Override public Object postProcessAfterInitialization(Object bean,String name) {
            if(bean instanceof com.hsmibot.workflow.service.WorkflowEventPublisher)return C7Backend.preserveHistoricalEvents(bean);
            if(!(bean instanceof MqttCommandService||bean instanceof MqttInbound||bean instanceof MqttWire))return bean;
            var proxy=new ProxyFactory(bean);proxy.setProxyTargetClass(true);
            proxy.addAdvice((MethodInterceptor)call->{
                try {
                    String method=call.getMethod().getName();Object[] a=call.getArguments();
                    if(bean instanceof MqttCommandService) {
                        if(method.equals("pending"))return command==0?List.of():List.of(command);
                        if(method.equals("prepare")&&!session.prepare((Long)a[0],a.length==1||(Boolean)a[1]))return null;
                    }
                    if(bean instanceof MqttWire&&method.equals("publish")) {
                        if((PREFIX+"commands").equals(a[0]))session.publication((String)a[1]);
                        else require((PREFIX+"result-acks").equals(a[0]),"C8_WRONG_PUBLICATION_TOPIC");
                    }
                    if(bean instanceof MqttInbound&&method.equals("accept")) {
                        var value=JSON.readTree((byte[])a[1]);session.inbound(value);
                        if(exports!=null&&"STEP_RESULT".equals(value.path("type").asText())) {
                            require(receiving.get()==null,"C8_EXPORT_NESTED_INBOUND");
                            receiving.set(exports.inbound((byte[])a[1]));
                            // Paho passes its raw `this` wire, bypassing Spring's publish proxy.
                            // Observe that exact callback wire; never create a second MQTT client.
                            var actual=(MqttWire)a[4];var received=receiving.get();
                            a[4]=new MqttWire(){
                                public boolean ready(){return actual.ready();}
                                public void publish(String topic,String payload,long expiry) {
                                    require((PREFIX+"result-acks").equals(topic),"C8_WRONG_PUBLICATION_TOPIC");
                                    actual.publish(topic,payload,expiry);
                                    exports.acknowledged(received,payload);
                                }
                            };
                            try{return call.proceed();}finally{receiving.remove();}
                        }
                    }
                    Object result=call.proceed();
                    if(exports!=null&&bean instanceof MqttWire&&method.equals("publish")) {
                        if((PREFIX+"commands").equals(a[0]))exports.commandPublished((String)a[1]);
                    }
                    return result;
                } catch(Throwable e){failure.compareAndSet(null,"FAILED");throw e;}
            });return proxy.getProxy();
        }
    }
    public static void main(String[] args) {
        C8Runtime.main(args);
    }
}
