package com.hsmibot.mission;

import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import com.hsmibot.media.repository.MediaStorageOperationRepository;
import com.hsmibot.media.service.MediaOperationLock;
import com.hsmibot.media.service.MediaService;
import com.hsmibot.media.service.MediaUploadFinalizer;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.MediaRetentionCleanup;
import com.hsmibot.workflow.mqtt.MqttMediaCoordinator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

/** Runs only against the dedicated loopback PostgreSQL test database. */
@EnabledIfEnvironmentVariable(named = "ISOLATED_SCHEMA_TEST_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/flyway_full_test")
class PostgresMqttMediaPolicyIntegrationTest extends MissionPatrolZoneIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MediaOperationLock operationLock;
    @Autowired MqttMediaCoordinator coordinator;
    @Autowired MediaService mediaService;
    @Autowired MediaUploadFinalizer finalizer;
    @Autowired MediaRetentionCleanup retention;
    com.hsmibot.media.service.MediaUploadAdmission admission;
    @Autowired com.hsmibot.media.service.MediaUploadAdmission contextAdmission;
    private String quotaAccount;
    private static final String CONTEXT_QUOTA_ACCOUNT = "mqtt_context_" + UUID.randomUUID().toString().replace("-", "");

    @org.junit.jupiter.api.BeforeEach void isolateAdmissionAccount() {
        contextAdmission.initializeQuotaAccount();
        ledgerReadiness.markReady();
        quotaAccount = "mqtt_test_" + UUID.randomUUID().toString().replace("-", "");
        admission = new com.hsmibot.media.service.MediaUploadAdmission(media, operationLock, transitions, jdbc, storage, manager, 26214400, 28311552, 5368709120L, quotaAccount);
        assertThat(jdbc.queryForObject("select count(*) from media_quota_account where account_id=?", Long.class, quotaAccount)).isZero();
    }
    @Autowired com.hsmibot.media.service.DurableMediaUploadService durableUpload;
    @Autowired com.hsmibot.media.repository.MediaStorageOperationTransitions transitions;
    @Autowired javax.sql.DataSource testDataSource;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;
    @MockitoSpyBean MediaStorageOperationRepository operationRepository;
    @MockitoSpyBean com.hsmibot.workflow.mqtt.MqttContract contractSpy;
    @MockitoSpyBean com.hsmibot.mission.execution.MissionExecutionService executionSpy;
    @MockitoSpyBean com.hsmibot.house.service.HouseAccess houseAccessSpy;
    @Autowired com.hsmibot.mapping.service.MappingService mappingService;
    @Autowired com.hsmibot.schedule.service.ScheduleService scheduler;
    @Autowired com.hsmibot.schedule.service.ScheduledMissionTrigger scheduledTrigger;
    @Autowired com.hsmibot.schedule.repository.ScheduleRepository scheduleRepository;
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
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
        properties.add("spring.datasource.hikari.connection-init-sql", () -> "SET lock_timeout = '" + (System.getenv("P03_LONG_LOCK_TIMEOUT") == null ? "1000ms" : "30000ms") + "'");
        if (System.getenv("P03_LONG_LOCK_TIMEOUT") != null) properties.add("spring.datasource.hikari.maximum-pool-size", () -> 8);
        properties.add("app.media.quota-account", () -> CONTEXT_QUOTA_ACCOUNT);
    }

    private String fixtureSql(String sql) {
        String suffix = "_" + quotaAccount.substring(quotaAccount.length()-8);
        for (String name : java.util.List.of("p03_quota_barrier", "p03_cycle_once", "p03_quota_cycle", "p03_rollback_evidence", "p03_rollback_after_account_update", "test_admission_failure_seq", "test_admission_deadlock", "test_admission_repeat_seq", "test_admission_repeat", "test_admission_timeout_seq", "test_admission_timeout", "p03_finalize_failure", "test_pause_admission_insert"))
            sql = sql.replaceAll("\\b" + name + "\\b", name + suffix);
        return sql;
    }

    @Test void mappingHouseLockBlocksRealMqttCoordinatorBeforeBothFinish() throws Exception {
        long mission=started(patrol()); long mediaId=ids(body(mission).path("input"))[0];
        String before=uploadStatus(mediaId);
        var mappingThread=new AtomicReference<Thread>(); var mqttThread=new AtomicReference<Thread>();
        var mappingPid=new java.util.concurrent.atomic.AtomicInteger(); var mqttPid=new java.util.concurrent.atomic.AtomicInteger();
        var locked=new CountDownLatch(1); var release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try {
            doAnswer(inv->{
                if(Thread.currentThread()==mqttThread.get())
                    mqttPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                Object result=inv.callRealMethod();
                if(Thread.currentThread()==mappingThread.get()){
                    mappingPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                    locked.countDown();
                    if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("mapping latch timeout");
                    return result;
                }
                return result;
            }).when(houseAccessSpy).lock(house);
            var mapping=pool.submit(()->{mappingThread.set(Thread.currentThread());
                return mappingService.deactivate(owner,map,new com.hsmibot.mapping.dto.MappingDtos.MapStatusWrite(
                        com.hsmibot.mapping.dto.MappingDtos.MapLifecycleStatus.INACTIVE,true,true));});
            assertThat(locked.await(10,TimeUnit.SECONDS)).isTrue();
            var mqttRun=pool.submit(()->{mqttThread.set(Thread.currentThread());return mqtt.prepare(mission);});
            long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(800); boolean observed=false;
            while(System.nanoTime()<end){
                if(mqttPid.get()!=0){
                    Boolean waiting=jdbc.queryForObject("select ? = any(pg_blocking_pids(?)) and wait_event_type='Lock' from pg_stat_activity where pid=?",
                            Boolean.class,mappingPid.get(),mqttPid.get(),mqttPid.get());
                    if(Boolean.TRUE.equals(waiting)){observed=true;break;}
                }
                Thread.sleep(10);
            }
            assertThat(observed).as("MQTT backend waits for Mapping transaction").isTrue();
            assertThat(jdbc.queryForObject("select count(*) from pg_locks where pid=? and granted",Long.class,mappingPid.get())).isGreaterThan(0L);
            release.countDown();
            assertThatThrownBy(()->mapping.get(10,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                    .satisfies(e->assertThat(((ApiException)e.getCause()).code()).isEqualTo("MAP_ACTIVE_USAGE"));
            mqttRun.get(10,TimeUnit.SECONDS);
            assertThat(uploadStatus(mediaId)).isEqualTo(before);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from media_quota_reservation r join media_storage_operation o on o.operation_id=r.operation_id where o.media_id=?",Long.class,mediaId)).isZero();
            verify(storage,never()).delete(anyString());
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void mqttHouseLockBlocksRealMappingBeforeBothFinish() throws Exception {
        long mission=started(patrol()); long mediaId=ids(body(mission).path("input"))[0];
        String before=uploadStatus(mediaId);
        var mqttThread=new AtomicReference<Thread>(); var mappingThread=new AtomicReference<Thread>();
        var mqttPid=new java.util.concurrent.atomic.AtomicInteger(); var mappingPid=new java.util.concurrent.atomic.AtomicInteger();
        var locked=new CountDownLatch(1); var release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try {
            doAnswer(inv->{
                if(Thread.currentThread()==mqttThread.get()){
                    mqttPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                    Object result=inv.callRealMethod(); locked.countDown();
                    if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("mqtt latch timeout");
                    return result;
                }
                if(Thread.currentThread()==mappingThread.get())
                    mappingPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                return inv.callRealMethod();
            }).when(houseAccessSpy).lock(house);
            var mqttRun=pool.submit(()->{mqttThread.set(Thread.currentThread());return mqtt.prepare(mission);});
            assertThat(locked.await(10,TimeUnit.SECONDS)).isTrue();
            var mapping=pool.submit(()->{mappingThread.set(Thread.currentThread());
                return mappingService.deactivate(owner,map,new com.hsmibot.mapping.dto.MappingDtos.MapStatusWrite(
                        com.hsmibot.mapping.dto.MappingDtos.MapLifecycleStatus.INACTIVE,true,true));});
            long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(800); boolean observed=false;
            while(System.nanoTime()<end){
                if(mappingPid.get()!=0){
                    Boolean waiting=jdbc.queryForObject("select ? = any(pg_blocking_pids(?)) and wait_event_type='Lock' from pg_stat_activity where pid=?",
                            Boolean.class,mqttPid.get(),mappingPid.get(),mappingPid.get());
                    if(Boolean.TRUE.equals(waiting)){observed=true;break;}
                }
                Thread.sleep(10);
            }
            assertThat(observed).as("Mapping backend waits for MQTT transaction").isTrue();
            assertThat(jdbc.queryForObject("select count(*) from pg_locks where pid=? and granted",Long.class,mqttPid.get())).isGreaterThan(0L);
            release.countDown(); mqttRun.get(10,TimeUnit.SECONDS);
            assertThatThrownBy(()->mapping.get(10,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                    .satisfies(e->assertThat(((ApiException)e.getCause()).code()).isEqualTo("MAP_ACTIVE_USAGE"));
            assertThat(uploadStatus(mediaId)).isEqualTo(before);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from media_quota_reservation r join media_storage_operation o on o.operation_id=r.operation_id where o.media_id=?",Long.class,mediaId)).isZero();
            verify(storage,never()).delete(anyString());
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void mappingReachesMapRobotMissionLocksBeforeMissionWait() throws Exception {
        long mission=started(patrol()); long mediaId=ids(body(mission).path("input"))[0];
        String before=uploadStatus(mediaId);
        jdbc.update("update mission set status='COMPLETED' where mission_id=?",mission);
        var holderPid=new java.util.concurrent.atomic.AtomicInteger();var mappingPid=new java.util.concurrent.atomic.AtomicInteger();
        var mappingThread=new AtomicReference<Thread>();var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try {
            var holder=pool.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                holderPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                jdbc.queryForObject("select mission_id from mission where mission_id=? for update",Long.class,mission);
                held.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
            }));
            assertThat(held.await(10,TimeUnit.SECONDS)).isTrue();
            doAnswer(inv->{if(Thread.currentThread()==mappingThread.get())mappingPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));return inv.callRealMethod();}).when(houseAccessSpy).lock(house);
            var mapping=pool.submit(()->{mappingThread.set(Thread.currentThread());return mappingService.deactivate(owner,map,
                new com.hsmibot.mapping.dto.MappingDtos.MapStatusWrite(com.hsmibot.mapping.dto.MappingDtos.MapLifecycleStatus.INACTIVE,true,true));});
            long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(800);boolean observed=false;
            while(System.nanoTime()<end){if(mappingPid.get()!=0){
                Boolean waiting=jdbc.queryForObject("select ? = any(pg_blocking_pids(?)) and wait_event_type='Lock' from pg_stat_activity where pid=?",Boolean.class,holderPid.get(),mappingPid.get(),mappingPid.get());
                if(Boolean.TRUE.equals(waiting)){observed=true;break;}}
                Thread.sleep(10);
            }
            assertThat(observed).isTrue();
            var locks=jdbc.queryForList("select c.relname from pg_locks l join pg_class c on c.oid=l.relation where l.pid=? and l.granted and l.mode='RowShareLock'",String.class,mappingPid.get());
            assertThat(locks).contains("map","robot","mission");
            release.countDown();assertThat(holder.get(10,TimeUnit.SECONDS)).isTrue();mapping.get(10,TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("select status from map where map_id=?",String.class,map)).isEqualTo("INACTIVE");
            assertThat(jdbc.queryForObject("select current_map_id from robot where robot_id=?",Long.class,robot)).isNull();
            assertThat(uploadStatus(mediaId)).isEqualTo(before);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
            verify(storage,never()).delete(anyString());
        } finally {release.countDown();pool.shutdownNow();}
    }

    @Test @EnabledIfEnvironmentVariable(named="P03_LONG_LOCK_TIMEOUT", matches="1")
    void distinctHousesContendOnSharedQuotaAndRollbackWithoutLeak() throws Exception {
        long mission=started(patrol());long firstMedia=ids(body(mission).path("input"))[0];
        long[] other=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
            var a=new com.hsmibot.account.entity.Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Second owner");a.setStatus(com.hsmibot.account.entity.AccountStatus.ACTIVE);a.setEmailVerifiedAt(java.time.Instant.now());entityManager.persist(a);
            var h=new com.hsmibot.house.entity.House();h.setOwnerAccount(a);h.setHouseName("Second house");h.setStatus("ACTIVE");entityManager.persist(h);
            var member=new com.hsmibot.house.entity.HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(com.hsmibot.house.entity.MemberRole.OWNER);member.setStatus(com.hsmibot.house.entity.MemberStatus.ACTIVE);member.setDisplayName("Owner");entityManager.persist(member);
            var r=new com.hsmibot.robot.entity.Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());entityManager.persist(r);
            var e=new com.hsmibot.mission.entity.MissionEvent();e.setRobot(r);e.setEventType("CAPTURE");entityManager.persist(e);
            var m=new com.hsmibot.media.entity.Media();m.setMissionEvent(e);m.setMediaType("IMAGE");m.setUploadStatus("PENDING");m.setUploadAttempt(0);entityManager.persist(m);
            var extra=new com.hsmibot.media.entity.Media();extra.setMissionEvent(e);extra.setMediaType("IMAGE");extra.setUploadStatus("PENDING");extra.setUploadAttempt(0);entityManager.persist(extra);entityManager.flush();
            return new long[]{h.getHouseId(),r.getRobotId(),m.getMediaId(),extra.getMediaId()};
        });
        assertThat(other[0]).isNotEqualTo(house);
        var service=new com.hsmibot.media.service.MediaUploadAdmission(media,operationLock,transitions,jdbc,manager,26214400,28311552,quotaAccount);
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',109051904,0,0,now())");
        var pool=Executors.newFixedThreadPool(3);var barrierHeld=new CountDownLatch(1);var release=new CountDownLatch(1);
        try {
            jdbc.execute(fixtureSql("create function p03_quota_barrier() returns trigger language plpgsql as $$ begin perform set_config('lock_timeout','30s',true); perform pg_advisory_xact_lock(1867543217); return new; end $$"));
            jdbc.execute(fixtureSql("create trigger p03_quota_barrier after update on media_quota_account for each row when (new.account_id='"+quotaAccount+"') execute function p03_quota_barrier()"));
            var holder=pool.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                jdbc.execute("select pg_advisory_xact_lock(1867543217)");barrierHeld.countDown();
                try{if(!release.await(30,TimeUnit.SECONDS))throw new IllegalStateException("barrier timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
            }));
            assertThat(barrierHeld.await(10,TimeUnit.SECONDS)).isTrue();
            var first=pool.submit(()->service.admit(robot,firstMedia));
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);Integer firstPid=null;
            while(System.nanoTime()<end && firstPid==null){var pids=jdbc.queryForList("select pid from pg_stat_activity where datname=current_database() and wait_event_type='Lock' and wait_event='advisory' and query ilike '%update media_quota_account%'",Integer.class);if(!pids.isEmpty())firstPid=pids.get(0);else Thread.sleep(10);}
            assertThat(firstPid).as("first admission reached quota update barrier").isNotNull();
            var second=pool.submit(()->service.admit(other[1],other[2]));
            end=System.nanoTime()+TimeUnit.SECONDS.toNanos(7);Integer secondPid=null;
            while(System.nanoTime()<end && secondPid==null){var pids=jdbc.queryForList("select pid from pg_stat_activity where datname=current_database() and wait_event_type='Lock' and ?=any(pg_blocking_pids(pid))",Integer.class,firstPid);if(!pids.isEmpty())secondPid=pids.get(0);else Thread.sleep(10);}
            if(secondPid==null && second.isDone())second.get(1,TimeUnit.SECONDS);
            assertThat(secondPid).as("second House reached quota row and waits on first admission").isNotNull();
            assertThat(jdbc.queryForObject("select count(*) from pg_locks where pid=? and relation='media_quota_account'::regclass and granted",Long.class,firstPid)).isGreaterThan(0L);
            release.countDown();assertThat(holder.get(10,TimeUnit.SECONDS)).isTrue();var a=first.get(10,TimeUnit.SECONDS);var b=second.get(10,TimeUnit.SECONDS);
            assertThat(a.operationId()).isNotEqualTo(b.operationId());
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id in (?,?) and status='RECEIVING'",Long.class,firstMedia,other[2])).isEqualTo(2L);
            assertThat(jdbc.queryForObject("select count(*) from media_quota_reservation where account_id='"+quotaAccount+"' and status='HELD'",Long.class)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("select reserved_bytes=(select sum(spool_bytes+staging_bytes) from media_quota_reservation where account_id='"+quotaAccount+"' and status='HELD') and reserved_bytes+published_bytes<=max_bytes from media_quota_account where account_id='"+quotaAccount+"'",Boolean.class)).isTrue();
            assertThatThrownBy(()->service.admit(other[1],other[3])).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_QUOTA_UNAVAILABLE"));
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,other[3])).isZero();
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(109051904L);
            assertThat(uploadStatus(firstMedia)).isEqualTo("PENDING");assertThat(uploadStatus(other[2])).isEqualTo("PENDING");
            verify(storage,never()).stage(anyString(),any(),anyLong());
        } finally {
            release.countDown();pool.shutdownNow();
            jdbc.execute(fixtureSql("drop trigger if exists p03_quota_barrier on media_quota_account"));jdbc.execute(fixtureSql("drop function if exists p03_quota_barrier()"));
            jdbc.update("delete from media_quota_reservation where account_id='"+quotaAccount+"'");jdbc.update("delete from media_storage_operation where media_id in (?,?,?)",firstMedia,other[2],other[3]);jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="P03_LONG_LOCK_TIMEOUT", matches="1")
    void admissionsRecoverFromRealQuotaDeadlockWithoutDuplicateLedger() throws Exception {
        long mission=started(patrol());var ids=ids(body(mission).path("input"));long firstMedia=ids[0],secondMedia=ids[1];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        var pool=Executors.newFixedThreadPool(3);var held=new CountDownLatch(1);var release=new CountDownLatch(1);
        var trace=new java.util.concurrent.ConcurrentHashMap<Long,java.util.List<String>>();
        java.util.function.Consumer<String> record=event->trace.computeIfAbsent(Thread.currentThread().threadId(),k->new java.util.concurrent.CopyOnWriteArrayList<>()).add(event);
        var observedJdbc=new JdbcTemplate(testDataSource) {
            @Override public int update(String sql,Object... args) {
                try{return super.update(sql,args);}
                catch(org.springframework.dao.DataAccessException failure){String state=sqlState(failure);if(state!=null)record.accept("SQL:"+state);throw failure;}
            }
        };
        var observedManager=(org.springframework.transaction.PlatformTransactionManager)java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(),new Class<?>[]{org.springframework.transaction.PlatformTransactionManager.class},(proxy,method,args)->{
                try {Object result=method.invoke(manager,args);if(method.getName().equals("getTransaction"))record.accept("BEGIN");
                    if(method.getName().equals("rollback"))record.accept("ROLLBACK_DONE");if(method.getName().equals("commit"))record.accept("COMMIT_DONE");return result;}
                catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}
            });
        assertThat(org.springframework.aop.support.AopUtils.isAopProxy(transitions)).isTrue();
        assertThatThrownBy(()->transitions.reserveUpload(firstMedia,UUID.randomUUID(),1,UUID.randomUUID(),quotaAccount,1,1,java.time.LocalDateTime.now()))
            .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        var proxyFactory=new org.springframework.aop.framework.ProxyFactory(transitions);
        proxyFactory.setProxyTargetClass(true);
        proxyFactory.addAdvice((org.aopalliance.intercept.MethodInterceptor) invocation->{
            try{return invocation.proceed();}
            catch(RuntimeException failure){String state=sqlState(failure);if(state!=null)record.accept("SQL:"+state);throw failure;}
        });
        var observedTransitions=(com.hsmibot.media.repository.MediaStorageOperationTransitions)proxyFactory.getProxy();
        var observedAdmission=new com.hsmibot.media.service.MediaUploadAdmission(media,operationLock,observedTransitions,observedJdbc,observedManager,26214400,28311552,quotaAccount);
        try {
            long before=jdbc.queryForObject("select deadlocks from pg_stat_database where datname=current_database()",Long.class);
            jdbc.execute(fixtureSql("create sequence p03_cycle_once"));
            jdbc.execute(fixtureSql(("""
                create function p03_quota_cycle() returns trigger language plpgsql as $$ begin
                  if nextval('p03_cycle_once')=1 then
                    perform pg_advisory_xact_lock(1867543229);
                    perform 1 from media where media_id=%d for update;
                  end if; return new;
                end $$
                """).formatted(secondMedia)));
            jdbc.execute(fixtureSql("create trigger p03_quota_cycle after update on media_quota_account for each row when (new.account_id='"+quotaAccount+"') execute function p03_quota_cycle()"));
            var holder=pool.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                jdbc.execute("select pg_advisory_xact_lock(1867543229)");held.countDown();
                try{if(!release.await(30,TimeUnit.SECONDS))throw new IllegalStateException("barrier timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
            }));
            assertThat(held.await(10,TimeUnit.SECONDS)).isTrue();
            var a=pool.submit(()->observedAdmission.admit(robot,firstMedia));
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);Integer firstPid=null;
            while(System.nanoTime()<end&&firstPid==null){var p=jdbc.queryForList("select pid from pg_stat_activity where datname=current_database() and wait_event='advisory' and query ilike '%update media_quota_account%'",Integer.class);if(!p.isEmpty())firstPid=p.get(0);else Thread.sleep(10);}
            assertThat(firstPid).isNotNull();
            var b=pool.submit(()->observedAdmission.admit(robot,secondMedia));
            end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);Integer secondPid=null;
            while(System.nanoTime()<end&&secondPid==null){var p=jdbc.queryForList("select pid from pg_stat_activity where datname=current_database() and wait_event_type='Lock' and ?=any(pg_blocking_pids(pid))",Integer.class,firstPid);if(!p.isEmpty())secondPid=p.get(0);else Thread.sleep(10);}
            assertThat(secondPid).as("second admission holds Media while waiting for quota").isNotNull();
            release.countDown();assertThat(holder.get(10,TimeUnit.SECONDS)).isTrue();
            var first=a.get(20,TimeUnit.SECONDS);var second=b.get(20,TimeUnit.SECONDS);
            assertThat(first.operationId()).isNotEqualTo(second.operationId());
            assertThat(trace.values()).hasSize(2);
            var victims=trace.values().stream().filter(events->events.contains("SQL:40P01")).toList();
            assertThat(victims).hasSize(1);
            assertThat(victims.get(0)).containsExactly("BEGIN","SQL:40P01","ROLLBACK_DONE","BEGIN","COMMIT_DONE");
            assertThat(trace.values().stream().filter(events->!events.contains("SQL:40P01")).findFirst().orElseThrow()).containsExactly("BEGIN","COMMIT_DONE");
            end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);long deadlocks=before;
            while(System.nanoTime()<end&&deadlocks==before){jdbc.execute("select pg_stat_clear_snapshot()");deadlocks=jdbc.queryForObject("select deadlocks from pg_stat_database where datname=current_database()",Long.class);if(deadlocks==before)Thread.sleep(100);}
            assertThat(deadlocks).as("PostgreSQL deadlock detector, not injected SQLSTATE").isGreaterThan(before);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id in (?,?) and status='RECEIVING'",Long.class,firstMedia,secondMedia)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("select count(*) from media_quota_reservation where account_id='"+quotaAccount+"' and status='HELD'",Long.class)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(109051904L);
            assertThat(jdbc.queryForObject("select reserved_bytes=(select sum(spool_bytes+staging_bytes) from media_quota_reservation where account_id='"+quotaAccount+"' and status='HELD') from media_quota_account where account_id='"+quotaAccount+"'",Boolean.class)).isTrue();
            assertThat(uploadStatus(firstMedia)).isEqualTo("PENDING");assertThat(uploadStatus(secondMedia)).isEqualTo("PENDING");
            verify(storage,never()).stage(anyString(),any(),anyLong());verify(storage,never()).publish(anyString(),anyString(),any());verify(storage,never()).cleanup(anyString());
        } finally {
            release.countDown();pool.shutdownNow();jdbc.execute(fixtureSql("drop trigger if exists p03_quota_cycle on media_quota_account"));jdbc.execute(fixtureSql("drop function if exists p03_quota_cycle()"));jdbc.execute(fixtureSql("drop sequence if exists p03_cycle_once"));
            jdbc.update("delete from media_quota_reservation where account_id='"+quotaAccount+"'");jdbc.update("delete from media_storage_operation where media_id in (?,?)",firstMedia,secondMedia);jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void admissionRollbackAfterQuotaUpdateLeavesNoLedgerOrLeak() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        String before=uploadStatus(mediaId);
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        try {
            jdbc.execute(fixtureSql("create sequence p03_rollback_evidence start 1"));
            jdbc.execute(fixtureSql("""
                create function p03_rollback_after_account_update() returns trigger language plpgsql as $$
                begin
                  if (select reserved_bytes from media_quota_account where account_id=new.account_id)=54525952
                     and exists (select 1 from media_storage_operation where operation_id=new.operation_id and status='RECEIVING')
                  then perform nextval('p03_rollback_evidence');
                  else raise exception 'quota update or operation absent before reservation insert'; end if;
                  raise exception 'test failure after quota update' using errcode='P0001';
                end $$
                """));
            jdbc.execute(fixtureSql("create trigger p03_rollback_after_account_update before insert on media_quota_reservation for each row when (new.account_id='"+quotaAccount+"') execute function p03_rollback_after_account_update()"));
            assertThatThrownBy(()->admission.admit(robot,mediaId)).satisfies(e->assertThat(sqlState(e)).isEqualTo("P0001"));
            assertThat(jdbc.queryForObject(fixtureSql("select last_value from p03_rollback_evidence"),Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject(fixtureSql("select is_called from p03_rollback_evidence"),Boolean.class)).isTrue();
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from media_quota_reservation where account_id='"+quotaAccount+"'",Long.class)).isZero();
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isZero();
            assertThat(uploadStatus(mediaId)).isEqualTo(before);
            verify(storage,never()).stage(anyString(),any(),anyLong());verify(storage,never()).publish(anyString(),anyString(),any());
        } finally {
            jdbc.execute(fixtureSql("drop trigger if exists p03_rollback_after_account_update on media_quota_reservation"));
            jdbc.execute(fixtureSql("drop function if exists p03_rollback_after_account_update()"));jdbc.execute(fixtureSql("drop sequence if exists p03_rollback_evidence"));
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="P03_LONG_LOCK_TIMEOUT", matches="1")
    void scheduledRequiresNewUsesSeparateConnectionWhileOuterRetainsScheduleLock() throws Exception {
        long prior=mission(patrol());long workflow=jdbc.queryForObject("select workflow_id from mission where mission_id=?",Long.class,prior);
        jdbc.update("update mission set status='COMPLETED' where mission_id=?",prior);
        jdbc.update("update robot set status='ONLINE', last_seen_at=timezone('UTC', now()) where robot_id=?",robot);
        var write=new com.hsmibot.schedule.dto.ScheduleDtos.Write("Probe",null,workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,false,"SKIP",0);
        long schedule=scheduler.create(owner,house,write).scheduleId();
        var outerPid=new java.util.concurrent.atomic.AtomicInteger();var innerPid=new java.util.concurrent.atomic.AtomicInteger();
        var workerThread=new AtomicReference<Thread>();var innerReady=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try {
            doAnswer(inv->{if(Thread.currentThread()==workerThread.get()){
                innerPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));innerReady.countDown();
                if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("inner latch timeout");}
                return inv.callRealMethod();
            }).when(houseAccessSpy).lock(house);
            var work=pool.submit(()->{workerThread.set(Thread.currentThread());return new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                outerPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                jdbc.queryForObject("select schedule_id from schedule where schedule_id=? for update",Long.class,schedule);
                return scheduledTrigger.trigger(owner,house,robot,workflow,schedule,"Probe","scheduler-probe-"+UUID.randomUUID());
            });});
            assertThat(innerReady.await(10,TimeUnit.SECONDS)).isTrue();assertThat(innerPid.get()).isNotEqualTo(outerPid.get());
            assertThat(jdbc.queryForObject("select count(*) from pg_locks where pid=? and relation='schedule'::regclass and mode='RowShareLock' and granted",Long.class,outerPid.get())).isGreaterThan(0L);
            var waiter=pool.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                jdbc.queryForObject("select schedule_id from schedule where schedule_id=? for update",Long.class,schedule);return true;
            }));
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);boolean blocked=false;
            while(System.nanoTime()<end){Boolean found=jdbc.queryForObject("select exists(select 1 from pg_stat_activity where wait_event_type='Lock' and ?=any(pg_blocking_pids(pid)))",Boolean.class,outerPid.get());if(Boolean.TRUE.equals(found)){blocked=true;break;}Thread.sleep(10);}
            assertThat(blocked).as("outer schedule lock survives inner REQUIRES_NEW").isTrue();
            release.countDown();assertThat(work.get(15,TimeUnit.SECONDS)).isNotNull();assertThat(waiter.get(15,TimeUnit.SECONDS)).isTrue();
        } finally {release.countDown();pool.shutdownNow();}
    }

    @Test @EnabledIfEnvironmentVariable(named="P03_LONG_LOCK_TIMEOUT", matches="1")
    void processDueRetainsScheduleLockWhileRequiresNewRuns() throws Exception {
        long prior=mission(patrol());long workflow=jdbc.queryForObject("select workflow_id from mission where mission_id=?",Long.class,prior);
        jdbc.update("update mission set status='COMPLETED' where mission_id=?",prior);
        jdbc.update("update robot set status='ONLINE', last_seen_at=timezone('UTC', now()) where robot_id=?",robot);
        jdbc.update("update schedule set enabled=false,status='PAUSED' where schedule_name='Probe processDue'");
        var write=new com.hsmibot.schedule.dto.ScheduleDtos.Write("Probe processDue",null,workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"SKIP",0);
        var created=scheduler.create(owner,house,write);
        long schedule=created.scheduleId();
        var stored=jdbc.queryForObject("select next_run_at from schedule where schedule_id=?",
                (rs,row)->rs.getObject(1,java.time.LocalDateTime.class),schedule);
        assertThat(java.time.Duration.between(created.nextRunAt(),stored).abs()).isLessThan(java.time.Duration.ofMillis(1));
        jdbc.update("update schedule set next_run_at=timezone('UTC', now())-interval '1 second' where schedule_id=?",schedule);
        var dueBeforeRun=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->
                scheduleRepository.lockDue(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC),50).stream()
                        .map(com.hsmibot.schedule.entity.Schedule::getScheduleId).toList());
        assertThat(dueBeforeRun).as("Hibernate lockDue sees the UTC-due fixture before processDue").contains(schedule);
        long deadlocksBefore=jdbc.queryForObject("select deadlocks from pg_stat_database where datname=current_database()",Long.class);
        var innerPid=new java.util.concurrent.atomic.AtomicInteger();var scheduleWaiterPid=new java.util.concurrent.atomic.AtomicInteger();
        var houseWaiterPid=new java.util.concurrent.atomic.AtomicInteger();
        var worker=new AtomicReference<Thread>();var ready=new CountDownLatch(1);
        var workerFailure=new AtomicReference<Throwable>();
        var scheduleWaiterReady=new CountDownLatch(1);var houseWaiterReady=new CountDownLatch(1);
        var release=new CountDownLatch(1);var commandRows=new java.util.concurrent.atomic.AtomicInteger();var pool=Executors.newFixedThreadPool(3);
        try {
            doAnswer(inv->{
                Object result=inv.callRealMethod();
                if(Thread.currentThread()==worker.get()){
                    innerPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                    Long scheduledMission=jdbc.queryForObject("select mission_id from mission where robot_id=? and trigger_type='SCHEDULE' order by mission_id desc limit 1",Long.class,robot);
                    // PATROL_ZONE now submits navigation only. Observe the actual command insert inside the transaction.
                    commandRows.set(jdbc.queryForObject("""
                        select count(*) from gateway_command c
                        join mission_step s on s.mission_step_id=c.mission_step_id
                        join mission_task t on t.mission_task_id=s.mission_task_id
                        where t.mission_id=?
                        """,Integer.class,scheduledMission));
                    jdbc.update("update house set owner_account_id=owner_account_id where house_id=?",house);
                    ready.countDown();
                    if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("scheduler latch timeout");
                }
                return result;
            }).when(executionSpy).releaseQueue(anyLong());
            var work=pool.submit(()->{
                worker.set(Thread.currentThread());
                try{scheduler.processDue();return true;}
                catch(RuntimeException|Error failure){workerFailure.set(failure);throw failure;}
            });
            boolean reachedStart=ready.await(10,TimeUnit.SECONDS);
            if(!reachedStart&&work.isDone()){
                try{work.get();}
                catch(ExecutionException failure){workerFailure.compareAndSet(null,failure.getCause());}
            }
            var dueAfterRun=java.util.List.<Long>of();
            var executionsAfterRun=java.util.List.<String>of();
            var jdbcDueAfterRun=java.util.List.<Long>of();
            var scheduleState=java.util.Map.<String,Object>of();
            if(!reachedStart){
                var dueParameter=java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);
                dueAfterRun=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->
                        scheduleRepository.lockDue(dueParameter,50).stream()
                                .map(com.hsmibot.schedule.entity.Schedule::getScheduleId).toList());
                executionsAfterRun=jdbc.queryForList("select status from schedule_execution where schedule_id=? order by execution_id",String.class,schedule);
                jdbcDueAfterRun=jdbc.queryForList("select schedule_id from schedule where schedule_id=? and enabled=true and status='ACTIVE' and next_run_at is not null and next_run_at<=?",
                        Long.class,schedule,dueParameter);
                scheduleState=jdbc.queryForMap("select next_run_at::text as next_run_at_utc_text,timezone('UTC',now())::text as database_utc_now,next_run_at<=timezone('UTC',now()) as is_due from schedule where schedule_id=?",schedule);
            }
            assertThat(reachedStart).as("processDue reached executionSpy.releaseQueue; post-run lockDue IDs=%s, JDBC parameter IDs=%s, schedule state=%s, execution statuses=%s, worker finished=%s, worker failure=%s",
                    dueAfterRun,jdbcDueAfterRun,scheduleState,executionsAfterRun,work.isDone(),
                    workerFailure.get()==null?null:workerFailure.get().toString()).isTrue();
            assertThat(commandRows.get()).isPositive();
            var holders=jdbc.queryForList("select distinct pid from pg_locks where relation='schedule'::regclass and mode='RowShareLock' and granted and pid<>?",Integer.class,innerPid.get());
            assertThat(holders).hasSize(1);int outerPid=holders.getFirst();
            assertThat(innerPid.get()).isNotEqualTo(outerPid);
            assertThat(jdbc.queryForObject("select exists(select 1 from pg_locks where pid=? and relation='house'::regclass and mode in ('RowShareLock','RowExclusiveLock') and granted)",Boolean.class,innerPid.get())).isTrue();
            assertThat(jdbc.queryForObject("select exists(select 1 from pg_locks where pid=? and relation='mission'::regclass and mode='RowShareLock' and granted)",Boolean.class,innerPid.get())).isTrue();
            assertThat(jdbc.queryForObject("select exists(select 1 from pg_locks where pid=? and relation='gateway_command'::regclass and mode='RowExclusiveLock' and granted)",Boolean.class,innerPid.get())).isTrue();
            assertThat(jdbc.queryForObject("select tgdeferrable and tginitdeferred from pg_trigger where tgrelid='house'::regclass and tgname='house_owner_consistent' and not tgisinternal",Boolean.class)).isTrue();
            var scheduleWaiter=pool.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                scheduleWaiterPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));scheduleWaiterReady.countDown();
                jdbc.queryForObject("select schedule_id from schedule where schedule_id=? for update",Long.class,schedule);return true;
            }));
            var houseWaiter=pool.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                houseWaiterPid.set(jdbc.queryForObject("select pg_backend_pid()",Integer.class));houseWaiterReady.countDown();
                jdbc.queryForObject("select house_id from house where house_id=? for update",Long.class,house);return true;
            }));
            assertThat(scheduleWaiterReady.await(10,TimeUnit.SECONDS)).isTrue();
            assertThat(houseWaiterReady.await(10,TimeUnit.SECONDS)).isTrue();
            assertThat(scheduleWaiterPid.get()).isNotIn(innerPid.get(),outerPid,houseWaiterPid.get());
            assertThat(houseWaiterPid.get()).isNotIn(innerPid.get(),outerPid);
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);boolean scheduleBlocked=false;boolean houseBlocked=false;
            while(System.nanoTime()<end && (!scheduleBlocked || !houseBlocked)){
                if(!scheduleBlocked){
                    Boolean found=jdbc.queryForObject("select wait_event_type='Lock' and ?=any(pg_blocking_pids(?)) from pg_stat_activity where pid=?",
                            Boolean.class,outerPid,scheduleWaiterPid.get(),scheduleWaiterPid.get());
                    scheduleBlocked=Boolean.TRUE.equals(found);
                }
                if(!houseBlocked){
                    Boolean found=jdbc.queryForObject("select wait_event_type='Lock' and ?=any(pg_blocking_pids(?)) from pg_stat_activity where pid=?",
                            Boolean.class,innerPid.get(),houseWaiterPid.get(),houseWaiterPid.get());
                    houseBlocked=Boolean.TRUE.equals(found);
                }
                if(!scheduleBlocked || !houseBlocked)Thread.sleep(10);
            }
            assertThat(scheduleBlocked).as("independent connection waits on the Schedule row held by processDue").isTrue();
            assertThat(houseBlocked).as("independent connection waits on the House row held by the REQUIRES_NEW workflow").isTrue();
            assertThat(jdbc.queryForObject("select ?=any(pg_blocking_pids(?))",Boolean.class,outerPid,scheduleWaiterPid.get())).isTrue();
            assertThat(jdbc.queryForObject("select ?=any(pg_blocking_pids(?))",Boolean.class,innerPid.get(),houseWaiterPid.get())).isTrue();
            release.countDown();assertThat(work.get(15,TimeUnit.SECONDS)).isTrue();
            assertThat(scheduleWaiter.get(15,TimeUnit.SECONDS)).isTrue();assertThat(houseWaiter.get(15,TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.queryForObject("select status from schedule_execution where schedule_id=? order by execution_id desc limit 1",String.class,schedule)).isEqualTo("TRIGGERED");
            assertThat(jdbc.queryForObject("select deadlocks from pg_stat_database where datname=current_database()",Long.class)).isEqualTo(deadlocksBefore);
        } finally {release.countDown();pool.shutdownNow();}
    }

    @Test void admissionCommitsReceivingAndQuotaAndRejectsDuplicateAndQuotaOverflow() {
        long mission=started(patrol());var ids=ids(body(mission).path("input"));
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',60000000,0,0,now())");
        com.hsmibot.media.service.MediaUploadAdmission.Attempt attempt=null;
        try{
            attempt=admission.admit(robot,ids[0]);
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("RECEIVING");
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(54525952L);
            assertThatThrownBy(()->admission.admit(robot,ids[0])).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_OPERATION_PENDING"));
            assertThatThrownBy(()->admission.admit(robot,ids[1])).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_QUOTA_UNAVAILABLE"));
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,ids[1])).isZero();
            assertThatThrownBy(()->admission.admit(robot+999999,ids[2])).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_ROBOT_MISMATCH"));
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,ids[2])).isZero();
        }finally{
            if(attempt!=null){jdbc.update("delete from media_quota_reservation where operation_id=?",attempt.operationId());jdbc.update("delete from media_storage_operation where operation_id=?",attempt.operationId());}
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void admissionRejectsConflictingEventAndMissionRobotsWithoutSideEffects() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        var event=jdbc.queryForMap("select e.mission_event_id,e.robot_id from media m join mission_event e on e.mission_event_id=m.mission_event_id where m.media_id=?",mediaId);
        long eventId=((Number)event.get("mission_event_id")).longValue();
        Long otherRobot=jdbc.queryForObject("insert into robot(house_id,serial_number,status) values (?,?,?) returning robot_id",Long.class,house,UUID.randomUUID().toString(),"OFFLINE");
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        try {
            jdbc.update("update mission_event set robot_id=? where mission_event_id=?",otherRobot,eventId);
            assertThatThrownBy(()->admission.admit(robot,mediaId)).isInstanceOfSatisfying(ApiException.class,
                    e->assertThat(e.code()).isEqualTo("MEDIA_ASSOCIATION_INVALID"));
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isZero();
            assertThat(jdbc.queryForObject("select upload_status from media where media_id=?",String.class,mediaId)).isEqualTo("PENDING");
            verify(storage,never()).stage(anyString(),any(),anyLong());
        } finally {
            jdbc.update("update mission_event set robot_id=? where mission_event_id=?",event.get("robot_id"),eventId);
            jdbc.update("delete from robot where robot_id=?",otherRobot);
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void concurrentAdmissionsForSameMediaCreateOneAttempt() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        try{
            java.util.concurrent.Callable<Object> work=()->{start.await();try{return admission.admit(robot,mediaId);}catch(ApiException e){return e.code();}};
            var a=pool.submit(work);var b=pool.submit(work);start.countDown();
            var results=java.util.List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
            assertThat(results.stream().filter(com.hsmibot.media.service.MediaUploadAdmission.Attempt.class::isInstance).count()).isEqualTo(1);
            assertThat(results).contains("MEDIA_OPERATION_PENDING");
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status='RECEIVING'",Long.class,mediaId)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(54525952L);
        }finally{
            start.countDown();pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",mediaId);
            jdbc.update("delete from media_storage_operation where media_id=?",mediaId);
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void concurrentDifferentMediaCannotOverreserveSameQuotaAccount() throws Exception {
        long mission=started(patrol());var mediaIds=ids(body(mission).path("input"));
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',60000000,0,0,now()) on conflict(account_id) do update set max_bytes=excluded.max_bytes where media_quota_account.published_bytes=0 and media_quota_account.reserved_bytes=0");
        var pool=Executors.newFixedThreadPool(2);var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
        try {
            java.util.function.LongFunction<Callable<Object>> work=id->()->{
                ready.countDown();if(!start.await(10,TimeUnit.SECONDS))throw new IllegalStateException("start timeout");
                try{return admission.admit(robot,id);}catch(ApiException e){return e.code();}
            };
            var a=pool.submit(work.apply(mediaIds[0]));var b=pool.submit(work.apply(mediaIds[1]));
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();start.countDown();
            var results=java.util.List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
            assertThat(results.stream().filter(com.hsmibot.media.service.MediaUploadAdmission.Attempt.class::isInstance).count()).isEqualTo(1);
            assertThat(results).contains("MEDIA_QUOTA_UNAVAILABLE");
            var account=jdbc.queryForMap("select max_bytes,published_bytes,reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'");
            assertThat(((Number)account.get("reserved_bytes")).longValue()).isEqualTo(54525952L);
            assertThat(((Number)account.get("published_bytes")).longValue()).isZero();
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id in (?,?) and status='RECEIVING'",Long.class,mediaIds[0],mediaIds[1])).isEqualTo(1L);
            assertThat(jdbc.queryForObject("select coalesce(sum(spool_bytes+staging_bytes),0) from media_quota_reservation where account_id='"+quotaAccount+"' and status='HELD'",Long.class)).isEqualTo(54525952L);
            verify(storage,never()).stage(anyString(),any(),anyLong());
        } finally {
            start.countDown();pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id in (?,?))",mediaIds[0],mediaIds[1]);
            jdbc.update("delete from media_storage_operation where media_id in (?,?)",mediaIds[0],mediaIds[1]);
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void threeConcurrentAdmissionsReserveOnlyAvailableSharedQuota() throws Exception {
        long mission=started(patrol());var mediaIds=ids(body(mission).path("input"));
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',110000000,0,0,now())");
        var pool=Executors.newFixedThreadPool(3);var ready=new CountDownLatch(3);var start=new CountDownLatch(1);
        try {
            java.util.function.LongFunction<Callable<Object>> work=id->()->{
                ready.countDown();if(!start.await(10,TimeUnit.SECONDS))throw new IllegalStateException("start timeout");
                try{return admission.admit(robot,id);}catch(ApiException e){return e.code();}
            };
            var futures=java.util.List.of(pool.submit(work.apply(mediaIds[0])),pool.submit(work.apply(mediaIds[1])),pool.submit(work.apply(mediaIds[2])));
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();start.countDown();
            var results=new java.util.ArrayList<Object>();for(var future:futures)results.add(future.get(10,TimeUnit.SECONDS));
            assertThat(results.stream().filter(com.hsmibot.media.service.MediaUploadAdmission.Attempt.class::isInstance).count()).isEqualTo(2);
            assertThat(results.stream().filter("MEDIA_QUOTA_UNAVAILABLE"::equals).count()).isEqualTo(1);
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(109051904L);
            assertThat(jdbc.queryForObject("select coalesce(sum(spool_bytes+staging_bytes),0) from media_quota_reservation where account_id='"+quotaAccount+"' and status='HELD'",Long.class)).isEqualTo(109051904L);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id in (?,?,?) and status='RECEIVING'",Long.class,mediaIds[0],mediaIds[1],mediaIds[2])).isEqualTo(2L);
            verify(storage,never()).stage(anyString(),any(),anyLong());
        } finally {
            start.countDown();pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id in (?,?,?))",mediaIds[0],mediaIds[1],mediaIds[2]);
            jdbc.update("delete from media_storage_operation where media_id in (?,?,?)",mediaIds[0],mediaIds[1],mediaIds[2]);
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void admissionDeadlockRetriesOnceWithoutDuplicatingLedgerOrQuota() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        try {
            jdbc.execute(fixtureSql("create sequence test_admission_failure_seq"));
            jdbc.execute(fixtureSql("create function test_admission_deadlock() returns trigger language plpgsql as $$ begin if nextval('test_admission_failure_seq')=1 then raise exception using errcode='40P01',message='injected deadlock'; end if; return new; end $$"));
            jdbc.execute(fixtureSql("create trigger test_admission_deadlock before insert on media_quota_reservation for each row when (new.account_id='"+quotaAccount+"') execute function test_admission_deadlock()"));
            var attempt=admission.admit(robot,mediaId);
            assertThat(jdbc.queryForObject(fixtureSql("select last_value from test_admission_failure_seq"),Long.class)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("select generation from media_storage_operation where operation_id=?",Long.class,attempt.operationId())).isEqualTo(1L);
            assertThat(jdbc.queryForObject("select count(*) from media_quota_reservation where operation_id=? and status='HELD'",Long.class,attempt.operationId())).isEqualTo(1L);
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(54525952L);
            verify(storage,never()).stage(anyString(),any(),anyLong());
        } finally {
            jdbc.execute(fixtureSql("drop trigger if exists test_admission_deadlock on media_quota_reservation"));
            jdbc.execute(fixtureSql("drop function if exists test_admission_deadlock()"));jdbc.execute(fixtureSql("drop sequence if exists test_admission_failure_seq"));
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",mediaId);
            jdbc.update("delete from media_storage_operation where media_id=?",mediaId);jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void repeatedAdmissionDeadlockStopsAfterOneRetry() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        try {
            jdbc.execute(fixtureSql("create sequence test_admission_repeat_seq"));
            jdbc.execute(fixtureSql("create function test_admission_repeat() returns trigger language plpgsql as $$ begin perform nextval('test_admission_repeat_seq'); raise exception using errcode='40P01',message='injected deadlock'; end $$"));
            jdbc.execute(fixtureSql("create trigger test_admission_repeat before insert on media_quota_reservation for each row when (new.account_id='"+quotaAccount+"') execute function test_admission_repeat()"));
            assertThatThrownBy(()->admission.admit(robot,mediaId)).satisfies(e->assertThat(sqlState(e)).isEqualTo("40P01"));
            assertThat(jdbc.queryForObject(fixtureSql("select last_value from test_admission_repeat_seq"),Long.class)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isZero();
        } finally {
            jdbc.execute(fixtureSql("drop trigger if exists test_admission_repeat on media_quota_reservation"));
            jdbc.execute(fixtureSql("drop function if exists test_admission_repeat()"));jdbc.execute(fixtureSql("drop sequence if exists test_admission_repeat_seq"));
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void admissionLockTimeoutIsNotRetriedAndRollsBackLedger() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        try {
            jdbc.execute(fixtureSql("create sequence test_admission_timeout_seq"));
            jdbc.execute(fixtureSql("create function test_admission_timeout() returns trigger language plpgsql as $$ begin perform nextval('test_admission_timeout_seq'); raise exception using errcode='55P03',message='injected timeout'; end $$"));
            jdbc.execute(fixtureSql("create trigger test_admission_timeout before insert on media_quota_reservation for each row when (new.account_id='"+quotaAccount+"') execute function test_admission_timeout()"));
            assertThatThrownBy(()->admission.admit(robot,mediaId)).satisfies(e->assertThat(sqlState(e)).isEqualTo("55P03"));
            assertThat(jdbc.queryForObject(fixtureSql("select last_value from test_admission_timeout_seq"),Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isZero();
        } finally {
            jdbc.execute(fixtureSql("drop trigger if exists test_admission_timeout on media_quota_reservation"));
            jdbc.execute(fixtureSql("drop function if exists test_admission_timeout()"));jdbc.execute(fixtureSql("drop sequence if exists test_admission_timeout_seq"));
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void admittedAttemptStagesPreparesAndFinalizesWithoutFilesystemTransaction() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        com.hsmibot.media.service.MediaUploadAdmission.Attempt attempt=null;
        try{
            attempt=admission.admit(robot,mediaId);var context=com.hsmibot.media.service.UploadAttemptContext.from(attempt);
            var staged=new MediaStorage.StagedObject(attempt.stagingToken().toString(),3,"a".repeat(64));
            var stored=new MediaStorage.StoredObject(attempt.objectKey(),"image/jpeg",3,"a".repeat(64));
            doAnswer(i->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();return staged;}).when(storage).stage(eq(staged.token()),any(),eq(3L));
            doAnswer(i->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();return stored;}).when(storage).publish(stored.objectKey(),stored.contentType(),staged);
            doAnswer(i->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();return stored;}).when(storage).inspect(stored.objectKey(),stored.contentType());
            var response=durableUpload.upload(robot,context,new org.springframework.mock.web.MockMultipartFile("file","p.jpg","image/jpeg",new byte[]{1,2,3}));
            assertThat(response.uploadStatus()).isEqualTo("AVAILABLE");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("FINALIZED");
            assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(3L);
            verify(storage).cleanup(staged.token());
        }finally{
            if(attempt!=null){jdbc.update("delete from media_quota_reservation where operation_id=?",attempt.operationId());jdbc.update("delete from media_storage_operation where operation_id=?",attempt.operationId());}
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void staleAttemptIsRejectedBeforeStaging() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        com.hsmibot.media.service.MediaUploadAdmission.Attempt attempt=null;
        try{
            attempt=admission.admit(robot,mediaId);
            var invalid=new com.hsmibot.media.service.UploadAttemptContext(mediaId,attempt.operationId(),attempt.generation(),UUID.randomUUID(),attempt.stagingToken(),attempt.objectKey());
            assertThatThrownBy(()->durableUpload.upload(robot,invalid,new org.springframework.mock.web.MockMultipartFile("file","p.jpg","image/jpeg",new byte[]{1})))
                .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_ATTEMPT_STALE"));
            verify(storage,never()).stage(anyString(),any(),anyLong());
        }finally{
            if(attempt!=null){jdbc.update("delete from media_quota_reservation where operation_id=?",attempt.operationId());jdbc.update("delete from media_storage_operation where operation_id=?",attempt.operationId());}
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void stageFailureKeepsReceivingAndReservation() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        com.hsmibot.media.service.MediaUploadAdmission.Attempt attempt=null;
        try{
            attempt=admission.admit(robot,mediaId);var context=com.hsmibot.media.service.UploadAttemptContext.from(attempt);
            doThrow(new java.io.IOException("stage failure")).when(storage).stage(anyString(),any(),anyLong());
            assertThatThrownBy(()->durableUpload.upload(robot,context,new org.springframework.mock.web.MockMultipartFile("file","p.jpg","image/jpeg",new byte[]{1}))).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_STORAGE_UPLOAD_FAILED"));
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("RECEIVING");
            assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?",String.class,attempt.operationId())).isEqualTo("HELD");
            verify(storage,never()).cleanup(anyString());verify(storage,never()).publish(anyString(),anyString(),any());
        }finally{
            if(attempt!=null){jdbc.update("delete from media_quota_reservation where operation_id=?",attempt.operationId());jdbc.update("delete from media_storage_operation where operation_id=?",attempt.operationId());}
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void publishFailureKeepsPreparedAndReservation() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        com.hsmibot.media.service.MediaUploadAdmission.Attempt attempt=null;
        try{
            attempt=admission.admit(robot,mediaId);var context=com.hsmibot.media.service.UploadAttemptContext.from(attempt);
            var staged=new MediaStorage.StagedObject(attempt.stagingToken().toString(),1,"a".repeat(64));
            doReturn(staged).when(storage).stage(anyString(),any(),anyLong());
            doThrow(new java.io.IOException("publish failure")).when(storage).publish(anyString(),anyString(),any());
            assertThatThrownBy(()->durableUpload.upload(robot,context,new org.springframework.mock.web.MockMultipartFile("file","p.jpg","image/jpeg",new byte[]{1}))).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_STORAGE_UPLOAD_FAILED"));
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("PREPARED");
            assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?",String.class,attempt.operationId())).isEqualTo("HELD");
            verify(storage,never()).cleanup(anyString());
        }finally{
            if(attempt!=null){jdbc.update("delete from media_quota_reservation where operation_id=?",attempt.operationId());jdbc.update("delete from media_storage_operation where operation_id=?",attempt.operationId());}
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void durableAttemptPersistsRealLocalFileAndMetadata(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        var local=new com.hsmibot.media.service.LocalMediaStorage(temp.resolve("media").toString(),"",26214400,200000000,0,false,3,"LOCAL_VPS");
        var init=local.getClass().getDeclaredMethod("initialize");init.setAccessible(true);init.invoke(local);
        var release=local.getClass().getDeclaredMethod("releaseInstanceLock");release.setAccessible(true);
        com.hsmibot.media.service.MediaUploadAdmission.Attempt attempt=null;
        try{
            attempt=admission.admit(robot,mediaId);var context=com.hsmibot.media.service.UploadAttemptContext.from(attempt);
            var realFinalizer=new com.hsmibot.media.service.MediaUploadFinalizer(operationLock,local,transitions,manager);
            var service=new com.hsmibot.media.service.DurableMediaUploadService(media,local,operationLock,transitions,realFinalizer,jdbc,manager,26214400);
            byte[] bytes={1,2,3};
            var response=service.upload(robot,context,new org.springframework.mock.web.MockMultipartFile("file","p.jpg","image/jpeg",bytes));
            assertThat(response.uploadStatus()).isEqualTo("AVAILABLE");
            try(var input=local.open(context.objectKey())){assertThat(input.readAllBytes()).isEqualTo(bytes);}
            assertThat(java.nio.file.Files.exists(temp.resolve("media/.staging").resolve(context.stagingToken()+".part"))).isFalse();
            assertThat(jdbc.queryForObject("select storage_size_bytes from media where media_id=?",Long.class,mediaId)).isEqualTo(3L);
        }finally{
            release.invoke(local);
            if(attempt!=null){jdbc.update("delete from media_quota_reservation where operation_id=?",attempt.operationId());jdbc.update("delete from media_storage_operation where operation_id=?",attempt.operationId());}
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"P0001","40P01"})
    void publishedFileAndStagingSurviveFinalizeRollbackAndRetry(String failureState,@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        if ("1".equals(System.getenv("P03_REQUIRE_EXT4")))
            assertThat(java.nio.file.Files.getFileStore(temp).type()).isEqualTo("ext4");
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now()) on conflict(account_id) do update set max_bytes=excluded.max_bytes where media_quota_account.published_bytes=0 and media_quota_account.reserved_bytes=0");
        var local=spy(new com.hsmibot.media.service.LocalMediaStorage(temp.resolve("media").toString(),"",26214400,200000000,0,false,3,"LOCAL_VPS"));
        var init=com.hsmibot.media.service.LocalMediaStorage.class.getDeclaredMethod("initialize");init.setAccessible(true);init.invoke(local);
        var release=com.hsmibot.media.service.LocalMediaStorage.class.getDeclaredMethod("releaseInstanceLock");release.setAccessible(true);
        var transactionEvents=new java.util.concurrent.CopyOnWriteArrayList<String>();
        var observedManager=(org.springframework.transaction.PlatformTransactionManager)java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),new Class<?>[]{org.springframework.transaction.PlatformTransactionManager.class},(proxy,method,args)->{
                    try {
                        Object result=method.invoke(manager,args);
                        if(method.getName().equals("getTransaction"))transactionEvents.add("BEGIN");
                        if(method.getName().equals("commit"))transactionEvents.add("COMMIT");
                        if(method.getName().equals("rollback"))transactionEvents.add("ROLLBACK");
                        return result;
                    } catch(java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                });
        com.hsmibot.media.service.MediaUploadAdmission.Attempt attempt=null;
        try {
            attempt=admission.admit(robot,mediaId);var context=com.hsmibot.media.service.UploadAttemptContext.from(attempt);
            var service=new com.hsmibot.media.service.DurableMediaUploadService(media,local,operationLock,transitions,
                    new com.hsmibot.media.service.MediaUploadFinalizer(operationLock,local,transitions,observedManager),jdbc,observedManager,26214400);
            byte[] bytes={1,2,3};var file=new org.springframework.mock.web.MockMultipartFile("file","p.jpg","image/jpeg",bytes);
            var staging=temp.resolve("media/.staging").resolve(context.stagingToken()+".part");
            var canonical=temp.resolve("media/objects").resolve(context.objectKey());
            assertThat(java.nio.file.Files.exists(staging)).isFalse();assertThat(java.nio.file.Files.exists(canonical)).isFalse();
            jdbc.execute(fixtureSql("create function p03_finalize_failure() returns trigger language plpgsql as $$ begin if new.status='FINALIZED' then raise exception 'test finalize rollback' using errcode='"+failureState+"'; end if; return new; end $$"));
            jdbc.execute(fixtureSql("create trigger p03_finalize_failure before update on media_storage_operation for each row when (new.operation_id='"+context.operationId()+"'::uuid) execute function p03_finalize_failure()"));
            assertThatThrownBy(()->service.upload(robot,context,file)).satisfies(e->assertThat(sqlState(e)).isEqualTo(failureState));
            assertThat(transactionEvents).containsExactly("BEGIN","COMMIT","BEGIN","COMMIT","BEGIN","COMMIT","BEGIN","ROLLBACK");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,context.operationId())).isEqualTo("PREPARED");
            assertThat(jdbc.queryForObject("select accounting_status from media_storage_operation where operation_id=?",String.class,context.operationId())).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("select upload_status from media where media_id=?",String.class,mediaId)).isNotEqualTo("AVAILABLE");
            assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isZero();
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isPositive();
            assertThat(java.nio.file.Files.readAllBytes(staging)).isEqualTo(bytes);assertThat(java.nio.file.Files.readAllBytes(canonical)).isEqualTo(bytes);
            assertThat(java.nio.file.Files.size(staging)).isEqualTo(bytes.length);assertThat(java.nio.file.Files.size(canonical)).isEqualTo(bytes.length);
            String expected=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            assertThat(local.inspectStaging(context.stagingToken().toString()).sha256()).isEqualTo(expected);
            assertThat(local.inspect(context.objectKey(),"image/jpeg").sha256()).isEqualTo(expected);
            assertThat(java.nio.file.Files.isSameFile(staging,canonical)).isTrue();
            if ("1".equals(System.getenv("P03_REQUIRE_EXT4")))
                assertThat(java.nio.file.Files.getAttribute(staging,"unix:dev")).isEqualTo(java.nio.file.Files.getAttribute(canonical,"unix:dev"));
            Object originalFileKey=java.nio.file.Files.readAttributes(canonical,java.nio.file.attribute.BasicFileAttributes.class).fileKey();
            if ("1".equals(System.getenv("P03_REQUIRE_EXT4"))) assertThat(originalFileKey).isNotNull();
            verify(local,times(1)).stage(anyString(),any(),anyLong());verify(local,times(1)).publish(anyString(),anyString(),any());verify(local,never()).cleanup(anyString());
            jdbc.execute(fixtureSql("drop trigger p03_finalize_failure on media_storage_operation"));jdbc.execute(fixtureSql("drop function p03_finalize_failure()"));
            transactionEvents.clear();
            assertThat(service.upload(robot,context,file).uploadStatus()).isEqualTo("AVAILABLE");
            assertThat(transactionEvents).containsExactly("BEGIN","COMMIT","BEGIN","COMMIT","BEGIN","COMMIT","BEGIN","COMMIT");
            transactionEvents.clear();
            assertThat(service.upload(robot,context,file).uploadStatus()).isEqualTo("AVAILABLE");
            assertThat(transactionEvents).containsExactly("BEGIN","COMMIT","BEGIN","COMMIT");
            assertThat(java.nio.file.Files.exists(staging)).isFalse();assertThat(java.nio.file.Files.readAllBytes(canonical)).isEqualTo(bytes);
            assertThat(java.nio.file.Files.size(canonical)).isEqualTo(bytes.length);
            if(originalFileKey!=null)assertThat(java.nio.file.Files.readAttributes(canonical,java.nio.file.attribute.BasicFileAttributes.class).fileKey()).isEqualTo(originalFileKey);
            assertThat(local.inspect(context.objectKey(),"image/jpeg").sha256()).isEqualTo(expected);
            verify(local,times(1)).stage(anyString(),any(),anyLong());verify(local,times(2)).publish(anyString(),anyString(),any());verify(local,times(1)).cleanup(anyString());verify(local,never()).delete(anyString());
            assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(3L);
        } finally {
            jdbc.execute(fixtureSql("drop trigger if exists p03_finalize_failure on media_storage_operation"));jdbc.execute(fixtureSql("drop function if exists p03_finalize_failure()"));
            release.invoke(local);if(attempt!=null){jdbc.update("delete from media_quota_reservation where operation_id=?",attempt.operationId());jdbc.update("delete from media_storage_operation where operation_id=?",attempt.operationId());}
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void preparedAndFinalizedRetriesRequireMatchingBytes(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        long mission=started(patrol()); long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        var local=spy(new com.hsmibot.media.service.LocalMediaStorage(temp.resolve("media").toString(),"",26214400,200000000,0,false,3,"LOCAL_VPS"));
        var init=com.hsmibot.media.service.LocalMediaStorage.class.getDeclaredMethod("initialize");init.setAccessible(true);init.invoke(local);
        var release=com.hsmibot.media.service.LocalMediaStorage.class.getDeclaredMethod("releaseInstanceLock");release.setAccessible(true);
        com.hsmibot.media.service.MediaUploadAdmission.Attempt attempt=null;
        try {
            attempt=admission.admit(robot,mediaId); var context=com.hsmibot.media.service.UploadAttemptContext.from(attempt);
            var service=new com.hsmibot.media.service.DurableMediaUploadService(media,local,operationLock,transitions,
                    new com.hsmibot.media.service.MediaUploadFinalizer(operationLock,local,transitions,manager),jdbc,manager,26214400);
            var original=new org.springframework.mock.web.MockMultipartFile("file","p.jpg","image/jpeg",new byte[]{1,2,3});
            var different=new org.springframework.mock.web.MockMultipartFile("file","p.jpg","image/jpeg",new byte[]{1,2,4});
            doThrow(new java.io.IOException("injected publish failure")).doCallRealMethod().when(local).publish(anyString(),anyString(),any());
            assertThatThrownBy(()->service.upload(robot,context,original)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_STORAGE_UPLOAD_FAILED"));
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("PREPARED");
            assertThatThrownBy(()->service.upload(robot,context,different)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_ATTEMPT_CONTENT_MISMATCH"));
            var stagingFile=temp.resolve("media/.staging").resolve(context.stagingToken()+".part");
            java.nio.file.Files.write(stagingFile,new byte[]{3,2,1});
            assertThatThrownBy(()->service.upload(robot,context,original)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_STAGING_MISMATCH"));
            java.nio.file.Files.write(stagingFile,new byte[]{1,2,3});
            assertThat(service.upload(robot,context,original).uploadStatus()).isEqualTo("AVAILABLE");
            assertThat(service.upload(robot,context,original).uploadStatus()).isEqualTo("AVAILABLE");
            assertThatThrownBy(()->service.upload(robot,context,different)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_ATTEMPT_CONTENT_MISMATCH"));
            assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(3L);
            try(var input=local.open(context.objectKey())){assertThat(input.readAllBytes()).containsExactly(1,2,3);}
            verify(local,times(1)).stage(anyString(),any(),anyLong());
            var canonical=temp.resolve("media/objects").resolve(context.objectKey());
            java.nio.file.Files.write(canonical,new byte[]{3,2,1});
            assertThatThrownBy(()->service.upload(robot,context,original)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_CANONICAL_MISMATCH"));
            jdbc.update("update media set storage_sha256=? where media_id=?","b".repeat(64),mediaId);
            assertThatThrownBy(()->service.upload(robot,context,original)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("MEDIA_ATTEMPT_STALE"));
        } finally {
            release.invoke(local);
            if(attempt!=null){jdbc.update("delete from media_quota_reservation where operation_id=?",attempt.operationId());jdbc.update("delete from media_storage_operation where operation_id=?",attempt.operationId());}
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void invertedHouseMediaLocksProducePostgresDeadlockAndAllowRetry() throws Exception {
        long mission=started(patrol()); long mediaId=ids(body(mission).path("input"))[0];
        long houseId=jdbc.queryForObject("select house_id from robot where robot_id=?",Long.class,robot);
        var ready=new CountDownLatch(2);var proceed=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<String> mediaFirst=()->houseMediaLockProbe(mediaId,houseId,true,ready,proceed);
            java.util.concurrent.Callable<String> houseFirst=()->houseMediaLockProbe(mediaId,houseId,false,ready,proceed);
            var a=pool.submit(mediaFirst);var b=pool.submit(houseFirst);
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();proceed.countDown();
            assertThat(java.util.List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder("40P01","COMMITTED");
            assertThat(pool.submit(()->operationLock.withLock(mediaId,()->true)).get(5,TimeUnit.SECONDS)).isTrue();
            assertThat(houseMediaLockProbe(mediaId,houseId,true,new CountDownLatch(1),new CountDownLatch(0))).isEqualTo("COMMITTED");
        } finally {proceed.countDown();pool.shutdownNow();}
    }

    private String houseMediaLockProbe(long mediaId,long houseId,boolean mediaFirst,CountDownLatch ready,CountDownLatch proceed) {
        try {
            new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
                jdbc.execute("set local lock_timeout='5s'");
                String first=mediaFirst?"select media_id from media where media_id=? for update":"select house_id from house where house_id=? for update";
                String second=mediaFirst?"select house_id from house where house_id=? for update":"select media_id from media where media_id=? for update";
                jdbc.queryForObject(first,Long.class,mediaFirst?mediaId:houseId);ready.countDown();
                try {if(!proceed.await(10,TimeUnit.SECONDS))throw new IllegalStateException("barrier timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                jdbc.queryForObject(second,Long.class,mediaFirst?houseId:mediaId);
            });
            return "COMMITTED";
        } catch(RuntimeException e) {return sqlState(e);}
    }

    @Test void admissionQueuedBeforeMqttResultLeavesOperationAndMediaIntact() throws Exception {
        long id=started(patrol());var command=command(id);long mediaId=ids(body(id).path("input"))[0];
        var message=result(id,command,null,"NAV2_EXECUTION_FAILED");
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        var pool=Executors.newFixedThreadPool(2);var admissionThread=new AtomicReference<Thread>();var mqttThread=new AtomicReference<Thread>();
        var queued=new CountDownLatch(2);var attempt=new AtomicReference<com.hsmibot.media.service.MediaUploadAdmission.Attempt>();
        try {
            var tasks=operationLock.withLock(mediaId,()->{
                var first=pool.submit(()->{admissionThread.set(Thread.currentThread());queued.countDown();return admission.admit(robot,mediaId);});
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
                while(System.nanoTime()<until&&!waitingForMutex(admissionThread.get()))Thread.onSpinWait();
                assertThat(waitingForMutex(admissionThread.get())).isTrue();
                var second=pool.submit(()->{mqttThread.set(Thread.currentThread());queued.countDown();return receive(message);});
                try{assertThat(queued.await(5,TimeUnit.SECONDS)).isTrue();}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                return java.util.List.of(first,second);
            });
            attempt.set((com.hsmibot.media.service.MediaUploadAdmission.Attempt)tasks.get(0).get(10,TimeUnit.SECONDS));
            assertThatThrownBy(()->tasks.get(1).get(10,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                    .satisfies(e->assertThat(((ApiException)e.getCause()).code()).isEqualTo("MQTT_MEDIA_OPERATION_PENDING"));
            assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.get().operationId())).isEqualTo("RECEIVING");
            assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?",String.class,attempt.get().operationId())).isEqualTo("HELD");
        } finally {
            pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",mediaId);
            jdbc.update("delete from media_storage_operation where media_id=?",mediaId);
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void mqttBeforeAdmissionRevalidatesRobotAndAllowsValidRequest() throws Exception {
        mqttBeforeAdmission(false);
    }

    @Test void mqttBeforeAdmissionRejectsWrongRobotWithoutReservation() throws Exception {
        mqttBeforeAdmission(true);
    }

    private void mqttBeforeAdmission(boolean wrongRobot) throws Exception {
        long id=started(patrol());long mediaId=ids(body(id).path("input"))[0];
        var message=result(id,command(id),null,"NAV2_EXECUTION_FAILED");
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var worker=new AtomicReference<Thread>();
        var first=new java.util.concurrent.atomic.AtomicBoolean(true);var pool=Executors.newFixedThreadPool(2);
        try {
            doAnswer(inv->{var result=entityManager.createQuery("select o from MediaStorageOperation o where o.mediaId=:id order by o.generation",com.hsmibot.media.entity.MediaStorageOperation.class)
                    .setParameter("id",mediaId).setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();if(first.compareAndSet(true,false)){
                held.countDown();if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("timeout");}return result;
            }).when(operationRepository).lockByMediaId(mediaId);
            var mqttRun=pool.submit(()->receive(message));
            assertThat(held.await(10,TimeUnit.SECONDS)).isTrue();
            var admissionRun=pool.submit(()->{worker.set(Thread.currentThread());return admission.admit(wrongRobot?robot+999999:robot,mediaId);});
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(System.nanoTime()<until&&!waitingForMutex(worker.get()))Thread.onSpinWait();
            assertThat(waitingForMutex(worker.get())).isTrue();release.countDown();mqttRun.get(10,TimeUnit.SECONDS);
            if(wrongRobot){
                assertThatThrownBy(()->admissionRun.get(10,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                    .satisfies(e->assertThat(((ApiException)e.getCause()).code()).isEqualTo("MEDIA_ROBOT_MISMATCH"));
                assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
                assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isZero();
            } else {
                var attempt=admissionRun.get(10,TimeUnit.SECONDS);
                assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("RECEIVING");
                assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?",String.class,attempt.operationId())).isEqualTo("HELD");
            }
            assertThat(uploadStatus(mediaId)).isEqualTo("FAILED");
        }finally{
            release.countDown();pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",mediaId);
            jdbc.update("delete from media_storage_operation where media_id=?",mediaId);
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void keyShareDoesNotBlockMissionEventOwnershipUpdate() throws Exception {
        ownershipLockProbe("for key share",false);
    }

    @Test void noKeyUpdateBlocksMissionEventOwnershipUpdate() throws Exception {
        ownershipLockProbe("for no key update",true);
    }

    private void ownershipLockProbe(String mode,boolean mustBlock) throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        var association=jdbc.queryForMap("select e.mission_event_id,e.robot_id from media m join mission_event e on e.mission_event_id=m.mission_event_id where m.media_id=?",mediaId);
        long event=((Number)association.get("mission_event_id")).longValue();
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newSingleThreadExecutor();
        try {
            var holder=pool.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->{
                jdbc.queryForObject("select mission_event_id from mission_event where mission_event_id=? "+mode,Long.class,event);
                held.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
            }));
            assertThat(held.await(5,TimeUnit.SECONDS)).isTrue();
            if(mustBlock){
                assertThatThrownBy(()->new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
                    jdbc.execute("set local lock_timeout='300ms'");jdbc.update("update mission_event set robot_id=null where mission_event_id=?",event);
                })).satisfies(e->assertThat(sqlState(e)).isEqualTo("55P03"));
                assertThat(jdbc.queryForObject("select robot_id from mission_event where mission_event_id=?",Long.class,event)).isEqualTo(association.get("robot_id"));
            } else {
                new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
                    jdbc.execute("set local lock_timeout='300ms'");jdbc.update("update mission_event set robot_id=null where mission_event_id=?",event);
                });
                assertThat(jdbc.queryForObject("select robot_id from mission_event where mission_event_id=?",Long.class,event)).isNull();
            }
            release.countDown();assertThat(holder.get(5,TimeUnit.SECONDS)).isTrue();
        } finally {release.countDown();pool.shutdownNow();jdbc.update("update mission_event set robot_id=? where mission_event_id=?",association.get("robot_id"),event);}
    }

    @Test void committedReceivingCurrentlyDoesNotFenceEventOrRobotOwnershipWriters() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        var event=jdbc.queryForMap("select e.mission_event_id,e.robot_id,e.mission_id from media m join mission_event e on e.mission_event_id=m.mission_event_id where m.media_id=?",mediaId);
        long eventId=((Number)event.get("mission_event_id")).longValue();
        Long house=jdbc.queryForObject("select house_id from robot where robot_id=?",Long.class,robot);
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now()) on conflict(account_id) do nothing");
        try {
            var attempt=admission.admit(robot,mediaId);
            new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->
                    jdbc.update("update mission_event set robot_id=null,mission_id=null where mission_event_id=?",eventId));
            assertThat(jdbc.queryForObject("select mission_id from mission_event where mission_event_id=?",Long.class,eventId)).isNull();
            jdbc.update("update mission_event set robot_id=?,mission_id=? where mission_event_id=?",event.get("robot_id"),event.get("mission_id"),eventId);
            new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->
                    jdbc.update("update robot set house_id=null where robot_id=?",robot));
            assertThat(jdbc.queryForObject("select house_id from robot where robot_id=?",Long.class,robot)).isNull();
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("RECEIVING");
            assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?",String.class,attempt.operationId())).isEqualTo("HELD");
        } finally {
            jdbc.update("update robot set house_id=? where robot_id=?",house,robot);
            jdbc.update("update mission_event set robot_id=?,mission_id=? where mission_event_id=?",event.get("robot_id"),event.get("mission_id"),eventId);
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",mediaId);
            jdbc.update("delete from media_storage_operation where media_id=?",mediaId);jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void ownershipMutationAfterAdmissionReadCurrentlyCommitsStaleReservation() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        var association=jdbc.queryForMap("select e.mission_event_id,e.robot_id,e.mission_id from media m join mission_event e on e.mission_event_id=m.mission_event_id where m.media_id=?",mediaId);
        long event=((Number)association.get("mission_event_id")).longValue();
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now()) on conflict(account_id) do nothing");
        var pool=Executors.newSingleThreadExecutor();
        jdbc.execute(fixtureSql("create function test_pause_admission_insert() returns trigger language plpgsql as $$ begin perform pg_advisory_xact_lock(871234567); return new; end $$"));
        jdbc.execute(fixtureSql("create trigger test_pause_admission_insert before insert on media_storage_operation for each row when (new.media_id="+mediaId+") execute function test_pause_admission_insert()"));
        try (var connection=testDataSource.getConnection();var statement=connection.createStatement()) {
            statement.execute("select pg_advisory_lock(871234567)");
            try {
            var pending=pool.submit(()->admission.admit(robot,mediaId));
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);boolean waiting=false;
            while(System.nanoTime()<until){
                waiting=jdbc.queryForObject("select exists(select 1 from pg_locks where locktype='advisory' and not granted)",Boolean.class);
                if(waiting)break;Thread.onSpinWait();
            }
            assertThat(waiting).isTrue();
            jdbc.update("update mission_event set robot_id=null,mission_id=null where mission_event_id=?",event);
            assertThat(jdbc.queryForObject("select mission_id from mission_event where mission_event_id=?",Long.class,event)).isNull();
            statement.execute("select pg_advisory_unlock(871234567)");var attempt=pending.get(10,TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("RECEIVING");
            assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?",String.class,attempt.operationId())).isEqualTo("HELD");
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(54525952L);
            } finally { statement.execute("select pg_advisory_unlock(871234567)"); }
        } finally {
            pool.shutdownNow();
            jdbc.execute(fixtureSql("drop trigger if exists test_pause_admission_insert on media_storage_operation"));
            jdbc.execute(fixtureSql("drop function if exists test_pause_admission_insert()"));
            jdbc.update("update mission_event set robot_id=?,mission_id=? where mission_event_id=?",association.get("robot_id"),association.get("mission_id"),event);
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",mediaId);
            jdbc.update("delete from media_storage_operation where media_id=?",mediaId);jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void admissionReadsCommittedOwnershipAfterWaitingForMediaMutex() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        var association=jdbc.queryForMap("select e.mission_event_id,e.robot_id,e.mission_id from media m join mission_event e on e.mission_event_id=m.mission_event_id where m.media_id=?",mediaId);
        long event=((Number)association.get("mission_event_id")).longValue();
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now()) on conflict(account_id) do nothing");
        var pool=Executors.newSingleThreadExecutor();var thread=new AtomicReference<Thread>();var entered=new CountDownLatch(1);
        try {
            var future=operationLock.withLock(mediaId,()->{
                var pending=pool.submit(()->{thread.set(Thread.currentThread());entered.countDown();return admission.admit(robot,mediaId);});
                try{assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
                while(System.nanoTime()<until&&!waitingForMutex(thread.get()))Thread.onSpinWait();
                assertThat(waitingForMutex(thread.get())).isTrue();
                jdbc.update("update mission_event set robot_id=null,mission_id=null where mission_event_id=?",event);
                return pending;
            });
            assertThatThrownBy(()->future.get(10,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                .satisfies(e->assertThat(((ApiException)e.getCause()).code()).isEqualTo("MEDIA_ASSOCIATION_INVALID"));
            assertThat(jdbc.queryForObject("select count(*) from media_storage_operation where media_id=?",Long.class,mediaId)).isZero();
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isZero();
            verify(storage,never()).stage(anyString(),any(),anyLong());
        } finally {
            pool.shutdownNow();jdbc.update("update mission_event set robot_id=?,mission_id=? where mission_event_id=?",association.get("robot_id"),association.get("mission_id"),event);
            jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    @Test void admissionBeforeExplicitDeleteRetainsReceivingAndReservation() throws Exception {
        long mission=started(patrol());long mediaId=ids(body(mission).path("input"))[0];
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('"+quotaAccount+"',200000000,0,0,now())");
        var pool=Executors.newFixedThreadPool(2);var admissionThread=new AtomicReference<Thread>();var deleteThread=new AtomicReference<Thread>();
        try {
            var tasks=operationLock.withLock(mediaId,()->{
                var first=pool.submit(()->{admissionThread.set(Thread.currentThread());return admission.admit(robot,mediaId);});
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
                while(System.nanoTime()<until&&!waitingForMutex(admissionThread.get()))Thread.onSpinWait();
                assertThat(waitingForMutex(admissionThread.get())).isTrue();
                var second=pool.submit(()->{deleteThread.set(Thread.currentThread());mediaService.delete(owner,mediaId);return true;});
                until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
                while(System.nanoTime()<until&&!waitingForMutex(deleteThread.get()))Thread.onSpinWait();
                assertThat(waitingForMutex(deleteThread.get())).isTrue();return java.util.List.of(first,second);
            });
            var attempt=(com.hsmibot.media.service.MediaUploadAdmission.Attempt)tasks.get(0).get(10,TimeUnit.SECONDS);
            assertThatThrownBy(()->tasks.get(1).get(10,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                .satisfies(e->assertThat(((ApiException)e.getCause()).code()).isEqualTo("MEDIA_OPERATION_PENDING"));
            assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("RECEIVING");
            assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?",String.class,attempt.operationId())).isEqualTo("HELD");
            assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='"+quotaAccount+"'",Long.class)).isEqualTo(54525952L);
            verify(storage,never()).delete(anyString());
        } finally {
            pool.shutdownNow();jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",mediaId);
            jdbc.update("delete from media_storage_operation where media_id=?",mediaId);jdbc.update("delete from media_quota_account where account_id='"+quotaAccount+"'");
        }
    }

    private long nextGeneration(long mediaId) {
        return jdbc.queryForObject("select coalesce(max(generation),0)+1 from media_storage_operation where media_id=?", Long.class, mediaId);
    }

    @Test void activeUploadDefersResultAndPreservesMediaUntilRetried() {
        long id = started(patrol()); var command = command(id); long mediaId = ids(body(id).path("input"))[0];
        UUID operation = UUID.randomUUID();
        String key = "media/test-" + operation;
        long generation = nextGeneration(mediaId);
        jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                    object_key,staging_token,status,created_at,updated_at)
                values (?,?,?,?,'UPLOAD',?,?,'RECEIVING',now(),now())
                """, operation, mediaId, generation, UUID.randomUUID(), key, UUID.randomUUID());
        try {
            var message = result(id, command, null, "NAV2_EXECUTION_FAILED");
            assertThatThrownBy(() -> receive(message)).isInstanceOfSatisfying(ApiException.class,
                    e -> assertThat(e.code()).isEqualTo("MQTT_MEDIA_OPERATION_PENDING"));
            assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
            assertThat(missionStatus(id)).isEqualTo("RUNNING");
            jdbc.update("delete from media_storage_operation where operation_id=?", operation);
            receive(message);
            assertThat(uploadStatus(mediaId)).isEqualTo("FAILED");
        } finally { jdbc.update("delete from media_storage_operation where operation_id=?", operation); }
    }

    @Test void tokenChangedWhileMqttWaitsForMutexForcesFreshSnapshot() throws Exception {
        long id = started(patrol()); var command = command(id); long mediaId = ids(body(id).path("input"))[0];
        UUID operation = UUID.randomUUID(), oldToken = UUID.randomUUID(), newToken = UUID.randomUUID();
        long generation = nextGeneration(mediaId);
        jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                    object_key,staging_token,status,created_at,updated_at)
                values (?,?,?,?,'UPLOAD',?,?,'RECEIVING',now(),now())
                """, operation, mediaId, generation, oldToken, "media/test-" + operation, UUID.randomUUID());
        var message = result(id, command, null, "NAV2_EXECUTION_FAILED");
        var thread = new AtomicReference<Thread>(); var started = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            clearInvocations(operationRepository);
            var future = operationLock.withLock(mediaId, () -> {
                var pending = pool.submit(() -> { thread.set(Thread.currentThread()); started.countDown(); return receive(message); });
                try {
                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (System.nanoTime() < deadline && !waitingForMutex(thread.get())) Thread.onSpinWait();
                    assertThat(waitingForMutex(thread.get())).as("MQTT finished discovery and is waiting for Media mutex").isTrue();
                    jdbc.update("update media_storage_operation set generation=2,attempt_token=? where operation_id=?", newToken, operation);
                    return pending;
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            });
            assertThatThrownBy(() -> future.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                    .satisfies(e -> assertThat(((ApiException)e.getCause()).code()).isEqualTo("MQTT_MEDIA_OPERATION_PENDING"));
            verify(operationRepository, atLeast(2)).findByMediaIdOrderByGenerationAsc(mediaId);
            assertThat(jdbc.queryForObject("select attempt_token from media_storage_operation where operation_id=?", UUID.class, operation)).isEqualTo(newToken);
            assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
        } finally { pool.shutdownNow(); jdbc.update("delete from media_storage_operation where operation_id=?", operation); }
    }

    @Test void coordinatorRollbackReleasesMutexAndRollsBackMedia() throws Exception {
        long id = started(patrol()); long mediaId = ids(body(id).path("input"))[0];
        assertThatThrownBy(() -> coordinator.forMission(id, () -> {
            jdbc.update("update media set upload_status='FAILED' where media_id=?", mediaId);
            throw new IllegalStateException("injected rollback");
        })).hasMessageContaining("injected rollback");
        assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
        try (var pool = Executors.newSingleThreadExecutor()) {
            assertThat(pool.submit(() -> operationLock.withLock(mediaId, () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void changedMissionEventOwnershipWhileWaitingIsRejectedAfterFreshSnapshot() throws Exception {
        long mission = started(patrol()); var command = command(mission); long mediaId = ids(body(mission).path("input"))[0];
        long event = jdbc.queryForObject("select mission_event_id from media where media_id=?", Long.class, mediaId);
        long step = jdbc.queryForObject("select mission_step_id from mission_event where mission_event_id=?", Long.class, event);
        var message = result(mission, command, null, "NAV2_EXECUTION_FAILED");
        var thread = new AtomicReference<Thread>(); var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = operationLock.withLock(mediaId, () -> {
                var future = pool.submit(() -> { thread.set(Thread.currentThread()); return receive(message); });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (System.nanoTime() < deadline && !waitingForMutex(thread.get())) Thread.onSpinWait();
                assertThat(waitingForMutex(thread.get())).isTrue();
                jdbc.update("update mission_event set mission_step_id=null where mission_event_id=?", event);
                return future;
            });
            assertThatThrownBy(() -> pending.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                    .satisfies(e -> assertThat(((ApiException)e.getCause()).code()).isEqualTo("MQTT_MEDIA_OWNERSHIP_MISMATCH"));
            assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
            assertThat(missionStatus(mission)).isEqualTo("RUNNING");
            assertThat(pool.submit(() -> operationLock.withLock(mediaId, () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
        } finally { pool.shutdownNow(); jdbc.update("update mission_event set mission_step_id=? where mission_event_id=?", step, event); }
    }

    @Test void missionCancellationWaitsForMediaMutexBeforeCleanup() throws Exception {
        long mission = started(patrol()); var command = command(mission);
        var ids = new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx -> contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()));
        long mediaId = ids.getFirst(); var thread = new AtomicReference<Thread>(); var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = operationLock.withLock(mediaId, () -> {
                var future = pool.submit(() -> { thread.set(Thread.currentThread()); return service.transition(owner, mission, com.hsmibot.mission.entity.MissionStatus.CANCELLED, null); });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (System.nanoTime() < deadline && !waitingForMutex(thread.get())) Thread.onSpinWait();
                assertThat(waitingForMutex(thread.get())).isTrue();
                assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
                return future;
            });
            pending.get(10, TimeUnit.SECONDS);
            assertThat(uploadStatus(mediaId)).isEqualTo("FAILED");
            assertThat(missionStatus(mission)).isEqualTo("CANCELLED");
            assertThat(pool.submit(() -> operationLock.withLock(mediaId, () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
        } finally { pool.shutdownNow(); }
    }

    @Test void directCleanupWithoutMutexFailsClosedAndRollsBack() {
        long mission = started(patrol()); var command = command(mission);
        var ids = new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx -> contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()));
        assertThatThrownBy(() -> new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx -> {
            var current = commands.findById(command.getCommandId()).orElseThrow();
            current.setStatus("CANCELED");
            execution.releaseReservedMedia(current);
        })).isInstanceOf(IllegalStateException.class).hasMessageContaining("mutex");
        assertThat(uploadStatus(ids.getFirst())).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select status from gateway_command where command_id=?", String.class, command.getCommandId())).isEqualTo("QUEUED");
        assertThat(missionStatus(mission)).isEqualTo("RUNNING");
    }

    @Test void uncommittedMediaIsInvisibleAndCleanupWithoutMutexStillRollsBack() throws Exception {
        long mission=started(patrol());var command=command(mission);
        long existing=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()).getFirst());
        var createdId=new AtomicReference<Long>();var pool=Executors.newSingleThreadExecutor();
        try {
            assertThatThrownBy(()->new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
                var original=media.findById(existing).orElseThrow();var created=new com.hsmibot.media.entity.Media();
                created.setMissionEvent(original.getMissionEvent());created.setMediaType("IMAGE");created.setFileName("uncommitted.jpg");
                created.setMimeType("image/jpeg");created.setUploadStatus("PENDING");created.setUploadAttempt(0);
                created.setCreatedAt(java.time.LocalDateTime.now());created.setMediaSource("ROBOT_EVENT");
                long id=media.saveAndFlush(created).getMediaId();createdId.set(id);
                try {
                    assertThat(pool.submit(()->jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id)).get(5,TimeUnit.SECONDS)).isZero();
                } catch(Exception e){throw new IllegalStateException(e);}
                doReturn(java.util.List.of(id)).when(contractSpy).reservedMedia(any());
                execution.releaseReservedMedia(commands.findById(command.getCommandId()).orElseThrow());
            })).isInstanceOf(IllegalStateException.class).hasMessageContaining("mutex");
            assertThat(createdId.get()).isNotNull();
            assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,createdId.get())).isZero();
            assertThat(uploadStatus(existing)).isEqualTo("PENDING");
        } finally {pool.shutdownNow();}
    }

    @Test void requiresNewCannotSeeMediaCreatedInSuspendedTransaction() {
        long mission=started(patrol());var command=command(mission);
        long existing=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()).getFirst());
        var createdId=new AtomicReference<Long>();
        var inner=new org.springframework.transaction.support.TransactionTemplate(manager);
        inner.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThatThrownBy(()->new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(outer->{
            var original=media.findById(existing).orElseThrow();var created=new com.hsmibot.media.entity.Media();
            created.setMissionEvent(original.getMissionEvent());created.setMediaType("IMAGE");created.setFileName("requires-new.jpg");
            created.setMimeType("image/jpeg");created.setUploadStatus("PENDING");created.setUploadAttempt(0);
            created.setCreatedAt(java.time.LocalDateTime.now());created.setMediaSource("ROBOT_EVENT");
            long id=media.saveAndFlush(created).getMediaId();createdId.set(id);
            Long innerCount=inner.execute(tx->jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id));
            assertThat(innerCount).isEqualTo(0L);
            throw new IllegalStateException("rollback outer");
        })).isInstanceOf(IllegalStateException.class).hasMessage("rollback outer");
        assertThat(createdId.get()).isNotNull();
        assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,createdId.get())).isZero();
        assertThat(uploadStatus(existing)).isEqualTo("PENDING");
    }

    private com.hsmibot.media.entity.Media assignedMedia(long id, long existing) {
        var row=new com.hsmibot.media.entity.Media();row.setMediaId(id);
        row.setMissionEvent(media.findById(existing).orElseThrow().getMissionEvent());row.setMediaType("IMAGE");
        row.setFileName("preallocated-proof.jpg");row.setMimeType("image/jpeg");row.setUploadStatus("PENDING");
        row.setUploadAttempt(0);row.setCreatedAt(java.time.LocalDateTime.now());row.setMediaSource("ROBOT_EVENT");return row;
    }

    @Test void postgresIdentitySequenceSupportsExplicitInsertAndRollback() {
        long mission=started(patrol());var command=command(mission);
        long existing=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()).getFirst());
        String seq=jdbc.queryForObject("select pg_get_serial_sequence('media','media_id')",String.class);
        assertThat(seq).isEqualTo("public.media_media_id_seq");
        Long allocated=jdbc.queryForObject("select nextval(pg_get_serial_sequence('media','media_id'))",Long.class);
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
            Long event=jdbc.queryForObject("select mission_event_id from media where media_id=?",Long.class,existing);
            jdbc.update("insert into media(media_id,mission_event_id,media_type,file_name,mime_type,upload_status,upload_attempt,media_source,created_at) values (?,?, 'IMAGE','proof.jpg','image/jpeg','PENDING',0,'ROBOT_EVENT',now())",allocated,event);
            entityManager.flush();entityManager.clear();
            var jpaRow=entityManager.find(com.hsmibot.media.entity.Media.class,allocated);
            assertThat(jpaRow).isNotNull();assertThat(jpaRow.getMediaId()).isEqualTo(allocated);
            assertThat(jpaRow.getMissionEvent().getMissionEventId()).isEqualTo(event);
            assertThat(jdbc.queryForObject("select e.mission_id from media m join mission_event e on e.mission_event_id=m.mission_event_id where m.media_id=?",Long.class,allocated)).isEqualTo(mission);
            assertThat(jdbc.queryForObject("select e.mission_step_id from media m join mission_event e on e.mission_event_id=m.mission_event_id where m.media_id=?",Long.class,allocated)).isEqualTo(stepId(command));
            tx.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,allocated)).isZero();
        assertThat(jdbc.queryForObject("select nextval(pg_get_serial_sequence('media','media_id'))",Long.class)).isGreaterThan(allocated);
    }

    @Test void jdbcPrototypeInsertsNewStepEventMediaAndRollsBackTogether() {
        long mission=started(patrol());var command=command(mission);
        long id=jdbc.queryForObject("select nextval(pg_get_serial_sequence('media','media_id'))",Long.class);
        var stepId=new java.util.concurrent.atomic.AtomicReference<Long>();var eventId=new java.util.concurrent.atomic.AtomicReference<Long>();
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
            var source=commands.findById(command.getCommandId()).orElseThrow().getMissionStep();
            var step=new com.hsmibot.mission.entity.MissionStep();step.setMissionTask(source.getMissionTask());step.setTaskStep(source.getTaskStep());
            step.setSequenceNo(999);step.setStepType(source.getStepType());step.setAction(source.getAction());step.setStatus("PENDING");step.setRetryCount(0);step.setInputData(source.getInputData());
            entityManager.persist(step);entityManager.flush();stepId.set(step.getMissionStepId());
            var event=new com.hsmibot.mission.entity.MissionEvent();event.setMission(source.getMissionTask().getMission());event.setMissionStep(step);
            event.setEventType("MEDIA_CAPTURED");event.setSeverity("INFO");event.setSource("ROBOT");event.setIdempotencyKey("proof-"+UUID.randomUUID());
            entityManager.persist(event);entityManager.flush();eventId.set(event.getMissionEventId());
            var adapter=new PreallocatedMediaJdbcPrototype(jdbc,entityManager);var row=adapter.insert(id,event);
            assertThat(entityManager.contains(row)).isTrue();assertThat(row.getMediaId()).isEqualTo(id);
            assertThat(row.getMissionEvent().getMissionStep().getMissionStepId()).isEqualTo(stepId.get());
            row.setUploadError("managed-change");entityManager.flush();
            assertThat(jdbc.queryForObject("select upload_error from media where media_id=?",String.class,id)).isEqualTo("managed-change");
            assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id)).isEqualTo(1L);
            tx.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from mission_event where mission_event_id=?",Long.class,eventId.get())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from mission_step where mission_step_id=?",Long.class,stepId.get())).isZero();
    }

    @Test void jdbcPrototypeCanRetrySameIdAfterRollbackWithoutDuplicate() {
        long mission=started(patrol());var command=command(mission);
        long existing=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()).getFirst());
        long id=jdbc.queryForObject("select nextval(pg_get_serial_sequence('media','media_id'))",Long.class);
        for(int attempt=0;attempt<2;attempt++){
            new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
                var event=media.findById(existing).orElseThrow().getMissionEvent();
                var row=new PreallocatedMediaJdbcPrototype(jdbc,entityManager).insert(id,event);
                assertThat(row.getMediaId()).isEqualTo(id);
                assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id)).isEqualTo(1L);
                tx.setRollbackOnly();
            });
            assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id)).isZero();
        }
    }

    @Test void identityMappingRejectsAssignedIdOnPersistMergeAndSave() {
        long mission=started(patrol());var command=command(mission);
        long existing=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()).getFirst());
        for(String operation:java.util.List.of("persist","merge","save")){
            Long id=jdbc.queryForObject("select nextval(pg_get_serial_sequence('media','media_id'))",Long.class);
            Throwable failure=catchThrowable(()->new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
                var row=assignedMedia(id,existing);
                switch(operation){case "persist"->entityManager.persist(row);case "merge"->entityManager.merge(row);case "save"->media.save(row);default->throw new AssertionError();}
                entityManager.flush();
            }));
            assertThat(failure).as(operation).isInstanceOf(RuntimeException.class);
            Throwable root=failure;while(root.getCause()!=null)root=root.getCause();
            switch(operation){
                case "persist"->{assertThat(failure).isInstanceOf(jakarta.persistence.EntityExistsException.class);assertThat(root).isInstanceOf(org.hibernate.PersistentObjectException.class);}
                case "merge"->{assertThat(failure).isInstanceOf(jakarta.persistence.OptimisticLockException.class);assertThat(root).isInstanceOf(org.hibernate.StaleObjectStateException.class);}
                case "save"->{assertThat(failure).isInstanceOf(org.springframework.orm.ObjectOptimisticLockingFailureException.class);assertThat(root).isInstanceOf(org.hibernate.StaleObjectStateException.class);}
                default->throw new AssertionError();
            }
            assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id)).as(operation).isZero();
        }
    }

    @Test void jdbcSavepointsDoNotNotifySpringSynchronizationCallbacks() {
        var savepoints=new java.util.concurrent.atomic.AtomicInteger();var rollbacks=new java.util.concurrent.atomic.AtomicInteger();
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
            jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection->{
                var before=connection.setSavepoint();
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                    @Override public void savepoint(Object point){savepoints.incrementAndGet();}
                    @Override public void savepointRollback(Object point){rollbacks.incrementAndGet();}
                });
                var after=connection.setSavepoint();connection.rollback(after);connection.rollback(before);
                return null;
            });
            assertThat(savepoints.get()).isZero();assertThat(rollbacks.get()).isZero();
            tx.setRollbackOnly();
        });
    }

    @Test void currentJpaJdbcConnectionAllowsSqlSavepointAndPhysicalUnwrap() {
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
            entityManager.unwrap(org.hibernate.Session.class).doWork(connection->{
                assertThat(connection.isWrapperFor(org.postgresql.PGConnection.class)).isTrue();
                assertThat(connection.unwrap(org.postgresql.PGConnection.class)).isNotNull();
                try(var statement=connection.createStatement()){
                    statement.execute("SAVEPOINT hsmibot_test_only");
                    statement.execute("ROLLBACK TO SAVEPOINT hsmibot_test_only");
                    statement.execute("RELEASE SAVEPOINT hsmibot_test_only");
                }
            });
            tx.setRollbackOnly();
        });
    }

    @Test void springManagedNestedTransactionsNotifyRegisteredSynchronization() {
        var ds=jdbc.getDataSource();var tm=new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds);
        var outer=new org.springframework.transaction.support.TransactionTemplate(tm);
        var nested=new org.springframework.transaction.support.TransactionTemplate(tm);
        nested.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
        var savepoints=new java.util.concurrent.atomic.AtomicInteger();var rollbacks=new java.util.concurrent.atomic.AtomicInteger();
        outer.executeWithoutResult(tx->{
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
                @Override public void savepoint(Object point){savepoints.incrementAndGet();}
                @Override public void savepointRollback(Object point){rollbacks.incrementAndGet();}
            });
            nested.executeWithoutResult(inner->{assertThat(savepoints.get()).isEqualTo(1);inner.setRollbackOnly();});
            assertThat(rollbacks.get()).isEqualTo(1);tx.setRollbackOnly();
        });
    }

    @Test void applicationUsesJpaTransactionManagerAndNestedTransactionsAreDisabled() {
        assertThat(manager).isInstanceOf(org.springframework.orm.jpa.JpaTransactionManager.class);
        assertThat(((org.springframework.orm.jpa.JpaTransactionManager)manager).isNestedTransactionAllowed()).isFalse();
    }

    @Test void jdbcSavepointRollbackRemovesInsertedMediaButJpaMayRetainEntity() {
        long mission=started(patrol());var command=command(mission);
        long existing=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()).getFirst());
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx->{
            var before=jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<java.sql.Savepoint>) java.sql.Connection::setSavepoint);
            var original=media.findById(existing).orElseThrow();var created=new com.hsmibot.media.entity.Media();
            created.setMissionEvent(original.getMissionEvent());created.setMediaType("IMAGE");created.setFileName("savepoint.jpg");
            created.setMimeType("image/jpeg");created.setUploadStatus("PENDING");created.setUploadAttempt(0);
            created.setCreatedAt(java.time.LocalDateTime.now());created.setMediaSource("ROBOT_EVENT");
            long id=media.saveAndFlush(created).getMediaId();
            assertThat(entityManager.contains(created)).isTrue();
            jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection->{connection.rollback(before);return null;});
            assertThat(jdbc.queryForObject("select count(*) from media where media_id=?",Long.class,id)).isZero();
            assertThat(entityManager.contains(created)).as("persistence-context membership alone is not proof").isTrue();
            tx.setRollbackOnly();
        });
    }

    @Test void missionCleanupWaitsForDeleteAndDoesNotReviveMedia() throws Exception {
        long mission=started(patrol()); var command=command(mission);
        var ids=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()));
        long mediaId=ids.getFirst(); upload(mediaId);
        String key=jdbc.queryForObject("select object_key from media where media_id=?",String.class,mediaId);
        var deleting=new CountDownLatch(1); var release=new CountDownLatch(1); var thread=new AtomicReference<Thread>();
        doAnswer(invocation->{deleting.countDown(); if(!release.await(10,TimeUnit.SECONDS))throw new java.io.IOException("timeout");publishedObjects.remove(key);return null;}).when(storage).delete(key);
        var pool=Executors.newFixedThreadPool(2);
        try{
            var deletion=pool.submit(()->mediaService.delete(owner,mediaId));
            assertThat(deleting.await(10,TimeUnit.SECONDS)).isTrue();
            var cancellation=pool.submit(()->{thread.set(Thread.currentThread());execution.cancel(owner,mission,null);});
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(System.nanoTime()<deadline&&!waitingForMutex(thread.get()))Thread.onSpinWait();
            assertThat(waitingForMutex(thread.get())).isTrue();
            release.countDown(); deletion.get(10,TimeUnit.SECONDS); cancellation.get(10,TimeUnit.SECONDS);
            assertThat(uploadStatus(mediaId)).isEqualTo("DELETED");
            assertThat(missionStatus(mission)).isEqualTo("CANCELLED");
            assertThat(pool.submit(()->operationLock.withLocks(ids,()->true)).get(5,TimeUnit.SECONDS)).isTrue();
        }finally{release.countDown();pool.shutdownNow();}
    }

    @Test void retentionWaitsForMissionCleanupAndRechecksEligibility() throws Exception {
        long mission=started(patrol());var command=command(mission);
        var ids=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()));
        long mediaId=ids.getFirst();upload(mediaId);
        String key=jdbc.queryForObject("select object_key from media where media_id=?",String.class,mediaId);
        jdbc.update("update media set uploaded_at=now()-interval '30 days',expires_at=now()-interval '20 days' where media_id=?",mediaId);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        var cancelThread=new AtomicReference<Thread>();var retentionThread=new AtomicReference<Thread>();
        doAnswer(call->{
            if(Thread.currentThread()==cancelThread.get()){entered.countDown();if(!release.await(15,TimeUnit.SECONDS))throw new IllegalStateException("timeout");}
            return entityManager.createQuery("select o from MediaStorageOperation o where o.mediaId=:id order by o.generation",com.hsmibot.media.entity.MediaStorageOperation.class)
                .setParameter("id",mediaId).setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();
        }).when(operationRepository).lockByMediaId(mediaId);
        var pool=Executors.newFixedThreadPool(2);
        try{
            var cancel=pool.submit(()->{cancelThread.set(Thread.currentThread());execution.cancel(owner,mission,null);});
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var cleanup=pool.submit(()->{retentionThread.set(Thread.currentThread());return retention.run(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC),false);});
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(System.nanoTime()<deadline&&!waitingForMutex(retentionThread.get()))Thread.onSpinWait();
            assertThat(waitingForMutex(retentionThread.get())).isTrue();assertThat(uploadStatus(mediaId)).isEqualTo("AVAILABLE");
            verify(storage,never()).delete(key);
            release.countDown();cancel.get(10,TimeUnit.SECONDS);cleanup.get(10,TimeUnit.SECONDS);
            assertThat(missionStatus(mission)).isEqualTo("CANCELLED");assertThat(uploadStatus(mediaId)).isEqualTo("DELETED");
            verify(storage,times(1)).delete(key);
        }finally{release.countDown();pool.shutdownNow();}
    }

    @Test void missionCleanupWaitsForFinalizerAndPreservesPublishedMedia() throws Exception {
        long mission=started(patrol()); var command=command(mission);
        var ids=new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx->contract.reservedMedia(commands.findById(command.getCommandId()).orElseThrow()));
        long mediaId=ids.getFirst(); UUID op=UUID.randomUUID(), token=UUID.randomUUID();
        String key="media/test-"+op, hash="a".repeat(64), account="cleanup-"+op;
        var object=new MediaStorage.StoredObject(key,"image/jpeg",2,hash);
        jdbc.update("insert into media_quota_account values (?,100,0,2,now())",account);
        long generation = nextGeneration(mediaId);
        jdbc.update("""
            insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,object_key,staging_token,status,expected_size,expected_sha256,content_type,created_at,updated_at)
            values (?,?,?,?,'UPLOAD',?,?,'PREPARED',2,?,'image/jpeg',now(),now())
            """,op,mediaId,generation,token,key,UUID.randomUUID(),hash);
        jdbc.update("insert into media_quota_reservation values (?,?,0,2,'HELD',now(),now())",op,account);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var thread=new AtomicReference<Thread>();
        doAnswer(i->{entered.countDown();if(!release.await(10,TimeUnit.SECONDS))throw new java.io.IOException("timeout");return object;}).when(storage).inspect(key,"image/jpeg");
        var pool=Executors.newFixedThreadPool(2);
        try{
            var upload=pool.submit(()->finalizer.finalizePublished(mediaId,op,generation,token,object,java.time.LocalDateTime.now()));
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var cancellation=pool.submit(()->{thread.set(Thread.currentThread());execution.cancel(owner,mission,null);});
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(System.nanoTime()<deadline&&!waitingForMutex(thread.get()))Thread.onSpinWait();
            assertThat(waitingForMutex(thread.get())).isTrue();release.countDown();
            assertThat(upload.get(10,TimeUnit.SECONDS)).isTrue();cancellation.get(10,TimeUnit.SECONDS);
            assertThat(uploadStatus(mediaId)).isEqualTo("AVAILABLE");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,op)).isEqualTo("FINALIZED");
            assertThat(missionStatus(mission)).isEqualTo("CANCELLED");
        }finally{release.countDown();pool.shutdownNow();jdbc.update("delete from media_quota_reservation where operation_id=?",op);jdbc.update("delete from media_storage_operation where operation_id=?",op);jdbc.update("delete from media_quota_account where account_id=?",account);}
    }

    @Test void mqttResultWaitsForDeleteAndDoesNotReviveDeletedMedia() throws Exception {
        long id = started(patrol()); var command = command(id); long mediaId = ids(body(id).path("input"))[0];
        upload(mediaId);
        String key = new org.springframework.transaction.support.TransactionTemplate(manager)
                .execute(tx -> media.findById(mediaId).orElseThrow().getObjectKey());
        var deleting = new CountDownLatch(1); var release = new CountDownLatch(1);
        var thread = new AtomicReference<Thread>(); var started = new CountDownLatch(1);
        doAnswer(invocation -> {
            deleting.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout");
            publishedObjects.remove(key);
            return null;
        }).when(storage).delete(key);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var deletion = pool.submit(() -> mediaService.delete(owner, mediaId));
            assertThat(deleting.await(10, TimeUnit.SECONDS)).isTrue();
            var message = result(id, command, null, "NAV2_EXECUTION_FAILED");
            var result = pool.submit(() -> { thread.set(Thread.currentThread()); started.countDown(); return receive(message); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline && !waitingForMutex(thread.get())) Thread.onSpinWait();
            assertThat(waitingForMutex(thread.get())).isTrue();
            release.countDown(); deletion.get(10, TimeUnit.SECONDS); result.get(10, TimeUnit.SECONDS);
            assertThat(uploadStatus(mediaId)).isEqualTo("DELETED");
            verify(storage, times(1)).delete(key);
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void mqttPrepareWaitsForUploadFinalizerAndKeepsPublishedMetadata() throws Exception {
        long id = started(patrol()); long mediaId = ids(body(id).path("input"))[0];
        UUID operation = UUID.randomUUID(), token = UUID.randomUUID();
        String key = "media/test-" + operation, hash = "a".repeat(64), account = "mqtt-" + operation;
        var expected = new MediaStorage.StoredObject(key, "image/jpeg", 2, hash);
        jdbc.update("insert into media_quota_account values (?,100,0,2,now())", account);
        long generation = nextGeneration(mediaId);
        jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                    object_key,staging_token,status,expected_size,expected_sha256,content_type,created_at,updated_at)
                values (?,?,?,?,'UPLOAD',?,?,'PREPARED',2,?,'image/jpeg',now(),now())
                """, operation, mediaId, generation, token, key, UUID.randomUUID(), hash);
        jdbc.update("insert into media_quota_reservation values (?,?,0,2,'HELD',now(),now())", operation, account);
        var inspecting = new CountDownLatch(1); var release = new CountDownLatch(1);
        var thread = new AtomicReference<Thread>(); var started = new CountDownLatch(1);
        doAnswer(invocation -> {
            inspecting.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout"); return expected;
        }).when(storage).inspect(key, "image/jpeg");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var upload = pool.submit(() -> finalizer.finalizePublished(mediaId, operation, generation, token, expected, java.time.LocalDateTime.now()));
            assertThat(inspecting.await(10, TimeUnit.SECONDS)).isTrue();
            var prepare = pool.submit(() -> { thread.set(Thread.currentThread()); started.countDown(); return mqtt.prepare(id); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline && !waitingForMutex(thread.get())) Thread.onSpinWait();
            assertThat(waitingForMutex(thread.get())).isTrue();
            release.countDown(); assertThat(upload.get(10, TimeUnit.SECONDS)).isTrue(); prepare.get(10, TimeUnit.SECONDS);
            assertThat(uploadStatus(mediaId)).isEqualTo("AVAILABLE");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?", String.class, operation)).isEqualTo("FINALIZED");
            assertThat(jdbc.queryForObject("select storage_sha256 from media where media_id=?", String.class, mediaId)).isEqualTo(hash);
        } finally {
            release.countDown(); pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id=?", operation);
            jdbc.update("delete from media_storage_operation where operation_id=?", operation);
            jdbc.update("delete from media_quota_account where account_id=?", account);
        }
    }

    @Test void retentionWaitsForMqttAndRechecksRunningMissionEligibility() throws Exception {
        long id = started(patrol()); var command = command(id); long mediaId = ids(body(id).path("input"))[0];
        upload(mediaId);
        String protectedKey = jdbc.queryForObject("select object_key from media where media_id=?", String.class, mediaId);
        jdbc.update("update media set uploaded_at=now()-interval '30 days', expires_at=now()-interval '20 days' where media_id=?", mediaId);
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var retentionStarted = new CountDownLatch(1);
        var mqttThread = new AtomicReference<Thread>(); var retentionThread = new AtomicReference<Thread>();
        doAnswer(invocation -> {
            if (Thread.currentThread() == mqttThread.get() && Long.valueOf(mediaId).equals(invocation.getArgument(0))) {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            }
            var states = jdbc.queryForList("select status from media_storage_operation where media_id=? order by generation for update", String.class, mediaId);
            assertThat(states).containsExactly("FINALIZED");
            return entityManager.createQuery("select o from MediaStorageOperation o where o.mediaId=:id order by o.generation", com.hsmibot.media.entity.MediaStorageOperation.class)
                    .setParameter("id", mediaId).setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();
        }).when(operationRepository).lockByMediaId(mediaId);
        var ack = json.createObjectNode().put("schemaVersion",2).put("type","COMMAND_ACK").put("robotId","hsmibot")
                .put("commandId",command.getCommandId()).put("missionId",id).put("missionStepId",stepId(command)).put("status","RECEIVED");
        var message = contract.parse(ack.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), "COMMAND_ACK");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var mqttResult = pool.submit(() -> { mqttThread.set(Thread.currentThread()); return mqtt.receive(message); });
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var cleanup = pool.submit(() -> { retentionThread.set(Thread.currentThread()); retentionStarted.countDown(); return retention.run(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC), false); });
            assertThat(retentionStarted.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline && !waitingForMutex(retentionThread.get())) Thread.onSpinWait();
            assertThat(waitingForMutex(retentionThread.get())).isTrue();
            release.countDown(); mqttResult.get(10, TimeUnit.SECONDS); cleanup.get(10, TimeUnit.SECONDS);
            assertThat(missionStatus(id)).isEqualTo("RUNNING");
            assertThat(uploadStatus(mediaId)).isEqualTo("AVAILABLE");
            verify(storage, never()).delete(protectedKey);
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void rowLockTimeoutRollsBackReleasesMutexAndAllowsFreshRetry() throws Exception {
        long id = started(patrol()); long mediaId = ids(body(id).path("input"))[0];
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holder = pool.submit(() -> new org.springframework.transaction.support.TransactionTemplate(manager).execute(status -> {
                jdbc.queryForObject("select media_id from media where media_id=? for update", Long.class, mediaId);
                locked.countDown();
                try { if (!release.await(45, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return true;
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            clearInvocations(operationRepository);
            assertThatThrownBy(() -> mqtt.prepare(id)).isInstanceOf(RuntimeException.class)
                    .hasStackTraceContaining("lock timeout").satisfies(e -> assertThat(sqlState(e)).isEqualTo("55P03"));
            assertThat(pool.submit(() -> operationLock.withLock(mediaId, () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
            release.countDown(); assertThat(holder.get(5, TimeUnit.SECONDS)).isTrue();
            mqtt.prepare(id);
            verify(operationRepository, atLeast(2)).findByMediaIdOrderByGenerationAsc(mediaId);
            assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void postgresDeadlockVictimRollsBackAndReleasesMediaMutex() throws Exception {
        long id = started(patrol()); long[] mediaIds = ids(body(id).path("input"));
        var ready = new CountDownLatch(2); var proceed = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> operationLock.withLock(mediaIds[0], () -> deadlockingWriter(mediaIds[0], mediaIds[1], "writer-a", ready, proceed)));
            var b = pool.submit(() -> operationLock.withLock(mediaIds[1], () -> deadlockingWriter(mediaIds[1], mediaIds[0], "writer-b", ready, proceed)));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            proceed.countDown();
            String left = a.get(10, TimeUnit.SECONDS), right = b.get(10, TimeUnit.SECONDS);
            assertThat(java.util.List.of(left, right)).containsExactlyInAnyOrder("40P01", "COMMITTED");
            var values = jdbc.queryForList("select upload_error from media where media_id in (?,?) order by media_id", String.class, mediaIds[0], mediaIds[1]);
            assertThat(values).hasSize(2).allMatch(value -> value.equals(left.equals("COMMITTED") ? "writer-a" : "writer-b"));
            assertThat(pool.submit(() -> operationLock.withLocks(java.util.List.of(mediaIds[1], mediaIds[0]), () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
            new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx -> {
                jdbc.update("update media set upload_error='retry' where media_id=?", mediaIds[0]);
                jdbc.update("update media set upload_error='retry' where media_id=?", mediaIds[1]);
            });
            assertThat(jdbc.queryForObject("select count(*) from media where media_id in (?,?) and upload_error='retry'", Integer.class, mediaIds[0], mediaIds[1])).isEqualTo(2);
        } finally { proceed.countDown(); pool.shutdownNow(); }
    }

    @Test void reverseMediaInputsSerializeIndependentTransactionsWithoutDeadlock() throws Exception {
        long id = started(patrol()); long[] ids = ids(body(id).path("input"));
        var start = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> { start.await(); return mediaSetWriter(java.util.List.of(ids[0], ids[1]), "first"); });
            var b = pool.submit(() -> { start.await(); return mediaSetWriter(java.util.List.of(ids[1], ids[0]), "second"); });
            start.countDown();
            assertThat(a.get(10, TimeUnit.SECONDS)).isTrue(); assertThat(b.get(10, TimeUnit.SECONDS)).isTrue();
            var values = jdbc.queryForList("select upload_error from media where media_id in (?,?) order by media_id", String.class, ids[0], ids[1]);
            assertThat(values).hasSize(2); assertThat(values.get(0)).isEqualTo(values.get(1));
            assertThat(pool.submit(() -> operationLock.withLocks(java.util.List.of(ids[1], ids[0]), () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
        } finally { start.countDown(); pool.shutdownNow(); }
    }

    @Test void mqttPrepareAndReceiveSerializeReverseDiscoveredMediaBeforeWriteTransaction() throws Exception {
        long id = started(patrol()); var command = command(id); long[] ids = ids(body(id).path("input"));
        var prepareThread = new AtomicReference<Thread>(); var receiveThread = new AtomicReference<Thread>();
        var inside = new CountDownLatch(1); var release = new CountDownLatch(1); var started = new CountDownLatch(1);
        var discoveredForward = new java.util.concurrent.atomic.AtomicBoolean();
        var discoveredReverse = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked") var original = (java.util.List<Long>) invocation.callRealMethod();
            if (Thread.currentThread() == prepareThread.get()) { discoveredForward.set(true); return original; }
            if (Thread.currentThread() == receiveThread.get()) {
                var reversed = new java.util.ArrayList<>(original); java.util.Collections.reverse(reversed);
                discoveredReverse.set(true); return reversed;
            }
            return original;
        }).when(contractSpy).reservedMedia(any());
        doAnswer(invocation -> {
            if (Thread.currentThread() == prepareThread.get()) {
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                for (long mediaId : ids) assertThat(operationLock.heldByCurrentThread(mediaId)).isTrue();
                inside.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            }
            return entityManager.createQuery("select o from MediaStorageOperation o where o.mediaId=:id order by o.generation", com.hsmibot.media.entity.MediaStorageOperation.class)
                    .setParameter("id", invocation.getArgument(0)).setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();
        }).when(operationRepository).lockByMediaId(ids[0]);
        var ack = json.createObjectNode().put("schemaVersion",2).put("type","COMMAND_ACK").put("robotId","hsmibot")
                .put("commandId",command.getCommandId()).put("missionId",id).put("missionStepId",stepId(command)).put("status","RECEIVED");
        var message = contract.parse(ack.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), "COMMAND_ACK");
        clearInvocations(executionSpy);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var prepare = pool.submit(() -> { prepareThread.set(Thread.currentThread()); return mqtt.prepare(id); });
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
            var receive = pool.submit(() -> { receiveThread.set(Thread.currentThread()); started.countDown(); return mqtt.receive(message); });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline && !waitingForMutex(receiveThread.get())) Thread.onSpinWait();
            assertThat(waitingForMutex(receiveThread.get())).isTrue();
            verify(executionSpy, times(1)).lock(id); // second worker has not entered its write transaction
            assertThat(discoveredForward.get()).isTrue(); assertThat(discoveredReverse.get()).isTrue();
            release.countDown(); prepare.get(10, TimeUnit.SECONDS); receive.get(10, TimeUnit.SECONDS);
            for (long mediaId : ids) assertThat(uploadStatus(mediaId)).isEqualTo("PENDING");
            assertThat(missionStatus(id)).isEqualTo("RUNNING");
            assertThat(pool.submit(() -> operationLock.withLocks(java.util.Arrays.stream(ids).boxed().toList(), () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void foreignMissionMediaReferenceIsRejectedBeforeWorkflowMutation() throws Exception {
        long firstMission = started(patrol()); long foreignMedia = ids(body(firstMission).path("input"))[0];
        jdbc.update("update mission set status='COMPLETED' where mission_id=?", firstMission);
        long secondMission = started(patrol()); var secondCommand = command(secondMission);
        long ownMedia = ids(body(secondMission).path("input"))[0];
        String beforeCommand = jdbc.queryForObject("select status from gateway_command where command_id=?", String.class, secondCommand.getCommandId());
        long beforeMessages = jdbc.queryForObject("select count(*) from gateway_message where mission_step_id=?", Long.class, stepId(secondCommand));
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked") var original = (java.util.List<Long>) invocation.callRealMethod();
            com.hsmibot.workflow.entity.GatewayCommand c = invocation.getArgument(0);
            if (!secondCommand.getCommandId().equals(c.getCommandId())) return original;
            var invalid = new java.util.ArrayList<>(original); invalid.add(foreignMedia); return invalid;
        }).when(contractSpy).reservedMedia(any());
        var message = result(secondMission, secondCommand, null, "NAV2_EXECUTION_FAILED");
        var firstThread = new AtomicReference<Thread>(); var secondThread = new AtomicReference<Thread>();
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (Thread.currentThread() == firstThread.get()) {
                entered.countDown();
                if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            }
            return entityManager.createQuery("select o from MediaStorageOperation o where o.mediaId=:id order by o.generation", com.hsmibot.media.entity.MediaStorageOperation.class)
                    .setParameter("id", foreignMedia).setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();
        }).when(operationRepository).lockByMediaId(foreignMedia);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> { firstThread.set(Thread.currentThread()); return mqtt.prepare(firstMission); });
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> { secondThread.set(Thread.currentThread()); return receive(message); });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline && !waitingForMutex(secondThread.get())) Thread.onSpinWait();
            assertThat(waitingForMutex(secondThread.get())).as("foreign workflow waits outside its write transaction").isTrue();
            assertThat(uploadStatus(foreignMedia)).isEqualTo("PENDING");
            release.countDown(); first.get(10, TimeUnit.SECONDS);
            assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class)
                    .satisfies(e -> assertThat(((ApiException) e.getCause()).code()).isEqualTo("MQTT_MEDIA_OWNERSHIP_MISMATCH"));
            assertThat(pool.submit(() -> operationLock.withLocks(java.util.List.of(foreignMedia, ownMedia), () -> true)).get(5, TimeUnit.SECONDS)).isTrue();
        } finally { release.countDown(); pool.shutdownNow(); }
        assertThat(uploadStatus(foreignMedia)).isEqualTo("PENDING");
        assertThat(uploadStatus(ownMedia)).isEqualTo("PENDING");
        assertThat(missionStatus(secondMission)).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("select status from gateway_command where command_id=?", String.class, secondCommand.getCommandId())).isEqualTo(beforeCommand);
        assertThat(jdbc.queryForObject("select count(*) from gateway_message where mission_step_id=?", Long.class, stepId(secondCommand))).isEqualTo(beforeMessages);
    }

    private boolean mediaSetWriter(java.util.List<Long> ids, String marker) {
        return operationLock.withLocks(ids, () -> Boolean.TRUE.equals(new org.springframework.transaction.support.TransactionTemplate(manager).execute(tx -> {
            for (long mediaId : ids.stream().sorted().toList()) {
                assertThat(operationLock.heldByCurrentThread(mediaId)).isTrue();
                jdbc.update("update media set upload_error=? where media_id=?", marker, mediaId);
            }
            return true;
        })));
    }

    @Test void finalizerMqttAndRetentionSerializeWithoutDeletingLiveMedia() throws Exception {
        long id = started(patrol()); long mediaId = ids(body(id).path("input"))[0];
        upload(mediaId);
        String key = new org.springframework.transaction.support.TransactionTemplate(manager)
                .execute(tx -> media.findById(mediaId).orElseThrow().getObjectKey());
        jdbc.update("update media set uploaded_at=now()-interval '30 days', expires_at=now()-interval '20 days' where media_id=?", mediaId);
        UUID operation = UUID.randomUUID(), token = UUID.randomUUID();
        String hash = "a".repeat(64), account = "three-" + operation;
        var expected = new MediaStorage.StoredObject(key, "image/jpeg", 2, hash);
        jdbc.update("insert into media_quota_account values (?,100,0,2,now())", account);
        long generation = nextGeneration(mediaId);
        jdbc.update("""
                insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                    object_key,staging_token,status,expected_size,expected_sha256,content_type,created_at,updated_at)
                values (?,?,?,?,'UPLOAD',?,?,'PREPARED',2,?,'image/jpeg',now(),now())
                """, operation, mediaId, generation, token, key, UUID.randomUUID(), hash);
        jdbc.update("insert into media_quota_reservation values (?,?,0,2,'HELD',now(),now())", operation, account);
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var mqttThread = new AtomicReference<Thread>(); var cleanupThread = new AtomicReference<Thread>();
        doAnswer(call -> {
            entered.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("test timeout"); return expected;
        }).when(storage).inspect(key, "image/jpeg");
        var pool = Executors.newFixedThreadPool(3);
        try {
            var pending = operationLock.withLock(mediaId, () -> {
                var fin = pool.submit(() -> finalizer.finalizePublished(mediaId, operation, generation, token, expected, java.time.LocalDateTime.now()));
                var mq = pool.submit(() -> { mqttThread.set(Thread.currentThread()); return mqtt.prepare(id); });
                var clean = pool.submit(() -> { cleanupThread.set(Thread.currentThread()); return retention.run(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC), false); });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (System.nanoTime() < deadline && (!waitingForMutex(mqttThread.get()) || !waitingForMutex(cleanupThread.get()))) Thread.onSpinWait();
                assertThat(waitingForMutex(mqttThread.get())).isTrue();
                assertThat(waitingForMutex(cleanupThread.get())).isTrue();
                jdbc.update("update media set upload_status='PENDING' where media_id=?", mediaId);
                return java.util.List.of(fin, mq, clean);
            });
            // Depending on mutex queue order, MQTT/retention may revalidate before finalizer; neither may delete.
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            for (var future : pending) future.get(10, TimeUnit.SECONDS);
            assertThat(uploadStatus(mediaId)).isEqualTo("AVAILABLE");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?", String.class, operation)).isEqualTo("FINALIZED");
            verify(storage, never()).delete(key);
        } finally {
            release.countDown(); pool.shutdownNow();
            jdbc.update("delete from media_quota_reservation where operation_id=?", operation);
            jdbc.update("delete from media_storage_operation where operation_id=?", operation);
            jdbc.update("delete from media_quota_account where account_id=?", account);
        }
    }

    @Test void retentionWaitsForMqttPrepareThenChecksActiveOperation() throws Exception {
        long id = started(patrol()); var command = command(id); long mediaId = ids(body(id).path("input"))[0];
        upload(mediaId);
        jdbc.update("update media set uploaded_at=now()-interval '30 days', expires_at=now()-interval '20 days' where media_id=?", mediaId);
        jdbc.update("update mission set status='COMPLETED' where mission_id=?", id);
        jdbc.update("update mission_step set status='COMPLETED' where mission_step_id=?", stepId(command));
        UUID op = UUID.randomUUID();
        long generation = nextGeneration(mediaId);
        jdbc.update("""
            insert into media_storage_operation(operation_id,media_id,generation,attempt_token,operation_type,
                object_key,staging_token,status,created_at,updated_at)
            values (?,?,?,?,'UPLOAD',?,?,'RECEIVING',now(),now())
            """, op, mediaId, generation, UUID.randomUUID(), "media/test-" + op, UUID.randomUUID());
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var mqttThread = new AtomicReference<Thread>(); var retentionThread = new AtomicReference<Thread>();
        doAnswer(invocation -> {
            if (Thread.currentThread() == mqttThread.get()) {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            }
            return entityManager.createQuery("select o from MediaStorageOperation o where o.mediaId=:id order by o.generation", com.hsmibot.media.entity.MediaStorageOperation.class)
                    .setParameter("id", mediaId).setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();
        }).when(operationRepository).lockByMediaId(mediaId);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var mq = pool.submit(() -> { mqttThread.set(Thread.currentThread()); return mqtt.prepare(id); });
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var clean = pool.submit(() -> { retentionThread.set(Thread.currentThread()); return retention.run(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC), false); });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline && !waitingForMutex(retentionThread.get())) Thread.onSpinWait();
            assertThat(waitingForMutex(retentionThread.get())).isTrue();
            release.countDown(); mq.get(10, TimeUnit.SECONDS); clean.get(10, TimeUnit.SECONDS);
            assertThat(uploadStatus(mediaId)).isEqualTo("AVAILABLE");
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?", String.class, op)).isEqualTo("RECEIVING");
            verify(storage, never()).delete(anyString());
        } finally { release.countDown(); pool.shutdownNow(); jdbc.update("delete from media_storage_operation where operation_id=?", op); }
    }

    private String deadlockingWriter(long first, long second, String marker, CountDownLatch ready, CountDownLatch proceed) {
        try {
            new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx -> {
                jdbc.execute("set local lock_timeout='5s'");
                jdbc.update("update media set upload_error=? where media_id=?", marker, first);
                ready.countDown();
                try { if (!proceed.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("barrier timeout"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                jdbc.update("update media set upload_error=? where media_id=?", marker, second);
            });
            return "COMMITTED";
        } catch (RuntimeException e) {
            String state = sqlState(e);
            if (state != null) return state;
            throw e;
        }
    }

    private static String sqlState(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause())
            if (cause instanceof java.sql.SQLException sql && sql.getSQLState() != null) return sql.getSQLState();
        return null;
    }

    private static boolean waitingForMutex(Thread thread) {
        if (thread == null || thread.getState() != Thread.State.WAITING) return false;
        for (StackTraceElement frame : thread.getStackTrace())
            if (frame.getClassName().equals(MediaOperationLock.class.getName()) && frame.getMethodName().equals("withLocks")) return true;
        return false;
    }
}
