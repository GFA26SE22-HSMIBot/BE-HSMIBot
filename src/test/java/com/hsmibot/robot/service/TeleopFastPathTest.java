package com.hsmibot.robot.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.realtime.StompAuthChannelInterceptor;
import com.hsmibot.robot.api.TeleopRequest;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * LIVE-01: a remote database made every frame older than its 350 ms validity and queued a backlog the
 * Robot kept receiving 44 s after release. These tests pin ingress aging, latest-wins fencing, STOP
 * priority and fail-closed admission, using a controllable monotonic clock.
 */
class TeleopFastPathTest {
    private static final long ACCOUNT = 1L, HOUSE = 10L, ROBOT = 7L;
    private static final long MS = 1_000_000L;
    /** Must match TeleopService.MOTION_OWNED (includes PAUSED for fire emergency). */
    private static final List<String> BUSY = List.of("RUNNING", "PAUSED", "CANCEL_REQUESTED", "RECONCILING");

    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicLong clock = new AtomicLong(1_000_000_000_000L);
    private final List<String> published = Collections.synchronizedList(new ArrayList<>());
    private HouseAccess access;
    private RobotRepository robots;
    private MissionRepository missions;
    private MqttWire wire;
    private TeleopService service;

    @BeforeEach void setUp() {
        access = mock(HouseAccess.class);
        robots = mock(RobotRepository.class);
        missions = mock(MissionRepository.class);
        wire = mock(MqttWire.class);
        when(wire.ready()).thenReturn(true);
        doAnswer(call -> published.add(call.getArgument(1))).when(wire).publish(any(), any(), anyLong());
        @SuppressWarnings("unchecked")
        ObjectProvider<MqttWire> wires = mock(ObjectProvider.class);
        when(wires.getIfAvailable()).thenReturn(wire);
        var house = new House(); house.setHouseId(HOUSE);
        var robot = new Robot(); robot.setRobotId(ROBOT); robot.setHouse(house);
        when(robots.findByRobotIdAndHouseHouseId(ROBOT, HOUSE)).thenReturn(Optional.of(robot));
        when(missions.existsByRobotRobotIdAndStatusIn(anyLong(), any())).thenReturn(false);
        service = new TeleopService(access, robots, missions, new MqttSettings(), wires, null, null, clock::get);
    }

    private static TeleopRequest drive(long sequence) {
        return new TeleopRequest(0.15, 0.0, ROBOT, "web-hold", sequence);
    }

    private static TeleopRequest stop(long sequence) {
        return new TeleopRequest(0.0, 0.0, ROBOT, "web-hold", sequence);
    }

    private TeleopService.Dispatch send(TeleopRequest request) {
        return service.dispatchTeleop(ACCOUNT, HOUSE, request, clock.get());
    }

    private void advance(long millis) {
        clock.addAndGet(millis * MS);
    }

    private List<Long> publishedSequences() {
        synchronized (published) {
            return published.stream().map(p -> json.readTree(p).path("sequence").asLong()).toList();
        }
    }

    private String code(Runnable call) {
        return assertThrows(ApiException.class, call::run).code();
    }

    @Test void aFrameOlderThan350MsIsDroppedBeforeAnyDatabaseCall() {
        long ingress = clock.get() - 351 * MS;
        assertEquals("TELEOP_FRAME_STALE", code(() -> service.dispatchTeleop(ACCOUNT, HOUSE, drive(1), ingress)));
        verifyNoInteractions(access, robots, missions);
        assertTrue(published.isEmpty());
    }

    @Test void sentAtIsTheIngressInstantAndIsNeverRefreshedAtPublication() {
        long ingress = clock.get();
        doAnswer(call -> { advance(200); return null; }).when(access).member(ACCOUNT, HOUSE);
        var before = Instant.now();
        service.dispatchTeleop(ACCOUNT, HOUSE, drive(1), ingress);
        var node = json.readTree(published.getFirst());
        var sentAt = Instant.parse(node.path("sentAt").asText());
        var expiresAt = Instant.parse(node.path("expiresAt").asText());
        assertEquals(Duration.ofMillis(350), Duration.between(sentAt, expiresAt), "the wire validity is unchanged");
        assertTrue(sentAt.isBefore(before.minusMillis(150)),
                "the 200 ms spent on admission is already counted in sentAt: " + sentAt + " vs " + before);
    }

    @Test void aSlowDatabaseDropsTheFrameButTheNextFrameUsesTheCachedAdmission() {
        doAnswer(call -> { advance(400); return null; }).when(access).member(ACCOUNT, HOUSE);
        assertEquals("TELEOP_FRAME_STALE", code(() -> send(drive(1))));
        assertTrue(published.isEmpty(), "a frame aged by the database round trip is not published late");
        send(drive(2));
        assertEquals(List.of(2L), publishedSequences());
        verify(access, times(1)).member(ACCOUNT, HOUSE);
    }

    @Test void fiftyFramesQueuedBehindASlowDatabaseLeaveNoBacklog() {
        // Frame 0 holds the only worker for 1 s; frames 1..9 arrive meanwhile and wait in the queue.
        long start = clock.get();
        doAnswer(call -> { advance(1000); return null; }).when(access).member(ACCOUNT, HOUSE);
        assertEquals("TELEOP_FRAME_STALE", code(() -> service.dispatchTeleop(ACCOUNT, HOUSE, drive(0), start)));
        var dropped = new ArrayList<Long>();
        for (long sequence = 1; sequence < 50; sequence++) {
            long ingress = start + sequence * 100 * MS;
            if (ingress > clock.get()) clock.set(ingress);        // later frames are handled as they arrive
            try {
                service.dispatchTeleop(ACCOUNT, HOUSE, drive(sequence), ingress);
            } catch (ApiException error) {
                assertEquals("TELEOP_FRAME_STALE", error.code());
                dropped.add(sequence);
            }
        }
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L), dropped, "only frames already older than 350 ms are dropped");
        var sequences = publishedSequences();
        assertEquals(7L, sequences.getFirst());
        assertEquals(49L, sequences.getLast());
        assertEquals(43, sequences.size());
        verify(access, times(1)).member(ACCOUNT, HOUSE);
        // The last frame is published the moment it arrives: nothing is left to drain after release.
        assertEquals(start + 4900 * MS, clock.get());
    }

    @Test void aNewerFrameSupersedesAnOlderOneThatArrivesLate() {
        send(drive(11));
        assertEquals("TELEOP_SEQUENCE_REPLAY", code(() -> send(drive(10))));
        assertEquals("TELEOP_SEQUENCE_REPLAY", code(() -> send(drive(11))));
        assertEquals(List.of(11L), publishedSequences());
    }

    @Test void noMovementFrameIsPublishedAfterAStopOfTheSameSession() {
        send(drive(5));
        send(stop(6));
        // Before LIVE01-FIX a STOP dropped the session's sequence, so a late frame 5 or 4 drove again.
        assertEquals("TELEOP_SEQUENCE_REPLAY", code(() -> send(drive(5))));
        assertEquals("TELEOP_SEQUENCE_REPLAY", code(() -> send(drive(4))));
        assertFalse(service.controlActive(ROBOT));
        send(drive(7));                                            // a new press has a higher sequence
        assertEquals(List.of(5L, 6L, 7L), publishedSequences());
    }

    @Test void aStopOvertakesAMovementFrameStuckInAdmission() throws Exception {
        send(drive(1));
        advance(TeleopService.ADMISSION_TTL_NANOS / MS + 1000);              // cached admission expired
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); release.await(5, TimeUnit.SECONDS); return null; })
                .when(access).member(ACCOUNT, HOUSE);
        var outcome = new AtomicReference<String>("PUBLISHED");
        var mover = new Thread(() -> {
            try { send(drive(2)); } catch (ApiException error) { outcome.set(error.code()); }
        });
        mover.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        send(stop(3));                                            // the holding session needs no database
        release.countDown();
        mover.join(5000);
        assertEquals("TELEOP_SEQUENCE_REPLAY", outcome.get());
        assertEquals(List.of(1L, 3L), publishedSequences());
        assertEquals(0.0, json.readTree(published.getLast()).path("linear").path("x").asDouble());
    }

    @Test void concurrentFramesNeverReachMqttOutOfOrder() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        var ready = new CountDownLatch(1);
        for (long sequence = 1; sequence <= 200; sequence++) {
            long s = sequence;
            pool.submit(() -> {
                ready.await();
                try { send(s % 25 == 0 ? stop(s) : drive(s)); } catch (ApiException ignored) { }
                return null;
            });
        }
        ready.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        // A STOP is never refused, whatever its sequence; a movement frame must be newer than everything
        // already published for the session, STOP included.
        long newest = -1;
        synchronized (published) {
            for (var payload : published) {
                var node = json.readTree(payload);
                long sequence = node.path("sequence").asLong();
                if (node.path("linear").path("x").asDouble() != 0.0) {
                    assertTrue(sequence > newest, "movement " + sequence + " published after " + newest);
                }
                newest = Math.max(newest, sequence);
            }
        }
        assertFalse(published.isEmpty());
    }

    /** Runs {@code body} inside simulated transaction synchronization and returns its callbacks. */
    private static List<TransactionSynchronization> inTransaction(Runnable body) {
        TransactionSynchronizationManager.initSynchronization();
        try {
            body.run();
            return List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test void aStartingMissionFencesTeleopUntilItsTransactionCompletesHoweverLongItTakes() {
        send(drive(1));
        var callbacks = inTransaction(() -> service.missionStarting(ROBOT));
        assertFalse(service.controlActive(ROBOT));
        // Not committed yet: the database still shows no Mission, and no amount of time lifts the fence.
        assertEquals("ROBOT_BUSY", code(() -> send(drive(2))));
        advance(Duration.ofMinutes(5).toMillis());
        assertEquals("ROBOT_BUSY", code(() -> send(drive(3))));
        // Committed: the Mission now owns motion.
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY)).thenReturn(true);
        callbacks.forEach(c -> c.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        assertEquals("ROBOT_BUSY", code(() -> send(drive(4))));
        // The Mission ended.
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY)).thenReturn(false);
        send(drive(5));
        assertEquals(List.of(1L, 5L), publishedSequences());
    }

    @Test void aRolledBackMissionStartLiftsTheFence() {
        send(drive(1));
        var callbacks = inTransaction(() -> service.missionStarting(ROBOT));
        callbacks.forEach(c -> c.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        send(drive(2));
        assertEquals(List.of(1L, 2L), publishedSequences());
    }

    @Test void leavingOrBeingRemovedRevokesAtOnceNotAfterTheCacheWindow() {
        send(drive(1));
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "HOUSE_ACCESS_DENIED", "denied"))
                .when(access).member(ACCOUNT, HOUSE);
        var callbacks = inTransaction(() -> service.accessRevoked(ACCOUNT, HOUSE));
        assertFalse(service.controlActive(ROBOT));
        assertEquals("HOUSE_ACCESS_DENIED", code(() -> send(drive(2))));
        callbacks.forEach(c -> c.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        assertEquals("HOUSE_ACCESS_DENIED", code(() -> send(drive(3))));
        assertEquals(List.of(1L), publishedSequences());
    }

    @Test void aDeactivatedAccountLosesEveryHouseAtOnce() {
        send(drive(1));
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_INACTIVE", "inactive")).when(access).member(ACCOUNT, HOUSE);
        service.accessRevoked(ACCOUNT, null);
        assertEquals("ACCOUNT_INACTIVE", code(() -> send(drive(2))));
        assertEquals(List.of(1L), publishedSequences());
    }

    @Test void aRevocationDuringAnAdmissionReadIsNotCachedAsAccess() throws Exception {
        advance(1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicLong();
        doAnswer(call -> {
            if (calls.incrementAndGet() == 1) { entered.countDown(); release.await(5, TimeUnit.SECONDS); return null; }
            throw new ApiException(HttpStatus.FORBIDDEN, "HOUSE_ACCESS_DENIED", "denied");
        }).when(access).member(ACCOUNT, HOUSE);
        var outcome = new AtomicReference<String>("PUBLISHED");
        var mover = new Thread(() -> {
            try { send(drive(1)); } catch (ApiException error) { outcome.set(error.code()); }
        });
        mover.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        service.accessRevoked(ACCOUNT, HOUSE);                    // committed while the read was in flight
        release.countDown();
        mover.join(5000);
        assertEquals("HOUSE_ACCESS_DENIED", outcome.get(), "the in-flight answer predates the revocation");
        assertTrue(published.isEmpty());
    }

    @Test void aStopFromAnotherSessionDropsAMovementFrameReceivedBeforeIt() throws Exception {
        send(drive(1));
        advance(TeleopService.ADMISSION_TTL_NANOS / MS + 1000);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); release.await(5, TimeUnit.SECONDS); return null; })
                .when(access).member(ACCOUNT, HOUSE);
        var outcome = new AtomicReference<String>("PUBLISHED");
        long movementIngress = clock.get();
        var mover = new Thread(() -> {
            try { service.dispatchTeleop(ACCOUNT, HOUSE, drive(2), movementIngress); }
            catch (ApiException error) { outcome.set(error.code()); }
        });
        mover.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        advance(10);
        // Another operator presses STOP: its own sequence says nothing about web-hold.
        doReturn(null).when(access).member(ACCOUNT, HOUSE);
        service.dispatchTeleop(2L, HOUSE, new TeleopRequest(0.0, 0.0, ROBOT, "web-other", 0L), clock.get());
        release.countDown();
        mover.join(5000);
        assertEquals("TELEOP_STOPPED", outcome.get());
        assertEquals(List.of(1L, 0L), publishedSequences());
        send(drive(3));                                           // a press after the STOP drives again
        assertEquals(3L, publishedSequences().getLast());
    }

    @Test void aMovementFrameWaitingForTheRobotLockNeverFollowsTheStopHoldingIt() throws Exception {
        send(drive(1));
        long movementIngress = clock.get();
        advance(10);
        var stopPublishing = new CountDownLatch(1);
        var releaseStop = new CountDownLatch(1);
        doAnswer(call -> {
            String payload = call.getArgument(1);
            if (json.readTree(payload).path("linear").path("x").asDouble() == 0.0) {
                stopPublishing.countDown();
                releaseStop.await(5, TimeUnit.SECONDS);
            }
            published.add(payload);
            return null;
        }).when(wire).publish(any(), any(), anyLong());
        var stopper = new Thread(() -> service.dispatchTeleop(2L, HOUSE,
                new TeleopRequest(0.0, 0.0, ROBOT, "web-other", 0L), clock.get()));
        stopper.start();
        assertTrue(stopPublishing.await(5, TimeUnit.SECONDS));    // the STOP holds the Robot lock
        var outcome = new AtomicReference<String>("PUBLISHED");
        var mover = new Thread(() -> {
            try { service.dispatchTeleop(ACCOUNT, HOUSE, new TeleopRequest(0.15, 0.0, ROBOT, "web-late", 1L), movementIngress); }
            catch (ApiException error) { outcome.set(error.code()); }
        });
        mover.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (mover.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(5);
        assertEquals(Thread.State.BLOCKED, mover.getState(), "the movement frame waits on the Robot lock");
        releaseStop.countDown();
        stopper.join(5000);
        mover.join(5000);
        assertEquals("TELEOP_STOPPED", outcome.get());
        assertEquals(List.of(1L, 0L), publishedSequences());
    }

    @Test void aStopIsStillPublishedWhileAMissionIsStarting() {
        send(drive(1));
        service.missionStarting(ROBOT);
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY)).thenReturn(true);
        send(stop(2));
        assertEquals(List.of(1L, 2L), publishedSequences());
    }

    @Test void revokedMembershipIsEnforcedOnceTheAdmissionWindowEnds() {
        send(drive(1));
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "HOUSE_ACCESS_DENIED", "denied"))
                .when(access).member(ACCOUNT, HOUSE);
        send(drive(2));                                           // still within the admission window
        advance(TeleopService.ADMISSION_TTL_NANOS / MS + 1000);
        assertEquals("HOUSE_ACCESS_DENIED", code(() -> send(drive(3))));
        assertEquals(List.of(1L, 2L), publishedSequences());
    }

    @Test void anUnavailableDatabaseFailsClosedAndIsNotCached() {
        doThrow(new DataAccessResourceFailureException("pool exhausted")).when(access).member(ACCOUNT, HOUSE);
        var error = assertThrows(ApiException.class, () -> send(drive(1)));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.status());
        assertEquals("TELEOP_UNAVAILABLE", error.code());
        doReturn(null).when(access).member(ACCOUNT, HOUSE);
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY))
                .thenThrow(new DataAccessResourceFailureException("timeout"));
        assertEquals("TELEOP_UNAVAILABLE", code(() -> send(drive(2))));
        assertTrue(published.isEmpty(), "no frame is published without a completed admission");
        verify(access, times(2)).member(ACCOUNT, HOUSE);
    }

    @Test void aLateStopReleasesTheBackendStateWithoutPublishingAnExpiredCommand() {
        send(drive(1));
        long ingress = clock.get();
        advance(400);
        service.dispatchTeleop(ACCOUNT, HOUSE, stop(2), ingress);
        assertFalse(service.controlActive(ROBOT));
        assertEquals(List.of(1L), publishedSequences());
        assertEquals("TELEOP_SEQUENCE_REPLAY", code(() -> send(drive(2))));
    }

    @Test void theInterceptorStampsIngressOnArrivalAndIgnoresAClientSuppliedValue() {
        var jwt = Jwt.withTokenValue("t").header("alg", "none").subject(String.valueOf(ACCOUNT)).build();
        var interceptor = new StompAuthChannelInterceptor(mock(JwtDecoder.class), access);
        for (boolean mutable : new boolean[]{true, false}) {
            var accessor = StompHeaderAccessor.create(StompCommand.SEND);
            accessor.setDestination("/app/houses/" + HOUSE + "/teleop");
            accessor.setUser(new JwtAuthenticationToken(jwt, List.of()));
            accessor.setNativeHeader(TeleopService.INGRESS_HEADER, "0");
            accessor.setLeaveMutable(mutable);
            var message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
            long before = System.nanoTime();
            var result = interceptor.preSend(message, null);
            long after = System.nanoTime();
            Long stamped = result.getHeaders().get(TeleopService.INGRESS_HEADER, Long.class);
            assertNotNull(stamped, "mutable=" + mutable);
            assertTrue(stamped >= before && stamped <= after, "mutable=" + mutable);
        }
    }

    @Test void theInterceptorKeepsTeleopMembershipAsLongAsTheAdmission() {
        var jwt = Jwt.withTokenValue("t").header("alg", "none").subject(String.valueOf(ACCOUNT)).build();
        var interceptor = new StompAuthChannelInterceptor(mock(JwtDecoder.class), access);
        var attributes = new java.util.concurrent.ConcurrentHashMap<String, Object>();
        clearInvocations(access);
        for (int i = 0; i < 3; i++) {
            var accessor = StompHeaderAccessor.create(StompCommand.SEND);
            accessor.setDestination("/app/houses/" + HOUSE + "/teleop");
            accessor.setUser(new JwtAuthenticationToken(jwt, List.of()));
            accessor.setSessionAttributes(attributes);
            accessor.setLeaveMutable(true);
            interceptor.preSend(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()), null);
        }
        verify(access, times(1)).member(ACCOUNT, HOUSE);
        var expiry = (Instant) attributes.get("teleop.member." + ACCOUNT + "." + HOUSE);
        var admission = Duration.ofNanos(TeleopService.ADMISSION_TTL_NANOS);
        assertTrue(expiry.isAfter(Instant.now().plus(admission).minusSeconds(5)));
        assertEquals(admission.toSeconds(), StompAuthChannelInterceptor.AUTH_CACHE_SECONDS);
    }
}
