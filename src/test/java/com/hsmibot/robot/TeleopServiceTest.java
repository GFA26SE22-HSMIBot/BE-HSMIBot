package com.hsmibot.robot;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.robot.api.TeleopRequest;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Teleop ownership, replay, arbitration and fail-closed MQTT behaviour, with no Spring context. */
class TeleopServiceTest {
    private static final long ACCOUNT = 1L, HOUSE = 10L, ROBOT = 7L;
    /** Must match TeleopService.MOTION_OWNED (includes PAUSED for fire emergency). */
    private static final List<String> BUSY = List.of("RUNNING", "PAUSED", "CANCEL_REQUESTED", "RECONCILING");

    private final JsonMapper json = JsonMapper.builder().build();
    private RobotRepository robots;
    private MissionRepository missions;
    private MqttWire wire;
    private MqttSettings settings;
    private TeleopService service;

    @BeforeEach void setUp() {
        var access = mock(HouseAccess.class);
        robots = mock(RobotRepository.class);
        missions = mock(MissionRepository.class);
        wire = mock(MqttWire.class);
        settings = new MqttSettings();
        @SuppressWarnings("unchecked")
        ObjectProvider<MqttWire> wires = mock(ObjectProvider.class);
        when(wires.getIfAvailable()).thenReturn(wire);
        when(wire.ready()).thenReturn(true);

        var house = new House(); house.setHouseId(HOUSE);
        var robot = new Robot(); robot.setRobotId(ROBOT); robot.setHouse(house);
        when(robots.findByRobotIdAndHouseHouseId(ROBOT, HOUSE)).thenReturn(Optional.of(robot));
        when(robots.findByHouseHouseIdOrderByRobotId(HOUSE)).thenReturn(List.of(robot));
        when(missions.existsByRobotRobotIdAndStatusIn(anyLong(), any())).thenReturn(false);

        service = new TeleopService(access, robots, missions, settings, wires);
    }

    private static TeleopRequest drive(String session, long sequence, double linearX) {
        return new TeleopRequest(linearX, 0.0, ROBOT, session, sequence);
    }

    private static TeleopRequest stop(String session, long sequence) {
        return new TeleopRequest(0.0, 0.0, ROBOT, session, sequence);
    }

    private String lastPayload() {
        var payload = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(wire, atLeastOnce()).publish(eq(settings.teleop()), payload.capture(), anyLong());
        return payload.getValue();
    }

    @Test void controlIsActiveOnlyDuringTheShortWindowOfANonStopCommand() throws Exception {
        assertFalse(service.controlActive(ROBOT));
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-window", 1, 0.15));
        assertTrue(service.controlActive(ROBOT));
        service.dispatchTeleop(ACCOUNT, HOUSE, stop("web-window", 2));
        assertFalse(service.controlActive(ROBOT), "a stop releases the window");
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-window", 3, 0.15));
        Thread.sleep(400);
        assertFalse(service.controlActive(ROBOT), "the 350 ms window expires on its own");
        assertFalse(service.controlActive(null));
    }

    @Test void publishesTheWireContractTheGatewaySchemaRequires() {
        assertEquals(ROBOT, service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15)).robotId());
        var node = json.readTree(lastPayload());
        assertEquals(2, node.path("schemaVersion").asInt());
        assertEquals("TELEOP", node.path("type").asText());
        assertEquals("hsmibot", node.path("robotId").asText());
        assertEquals("web-one", node.path("sessionId").asText());
        assertEquals(1, node.path("sequence").asInt());
        assertEquals(0.15, node.path("linear").path("x").asDouble());
        assertEquals(0.0, node.path("angular").path("z").asDouble());
        // The Gateway rejects any envelope whose key set differs, and requires both instants.
        var keys = new java.util.TreeSet<String>();
        node.propertyNames().forEach(keys::add);
        assertEquals(java.util.Set.of("schemaVersion", "type", "robotId", "sessionId", "sequence",
                "sentAt", "expiresAt", "linear", "angular"), keys);
        assertTrue(node.path("sentAt").asText().endsWith("Z"));
        assertTrue(node.path("expiresAt").asText().endsWith("Z"));
    }

    @Test void refusesWhenTheMqttWireCannotCarryTheCommand() {
        when(wire.ready()).thenReturn(false);
        var error = assertThrows(ApiException.class,
                () -> service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15)));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.status());
        assertEquals("TELEOP_UNAVAILABLE", error.code());
        verify(wire, never()).publish(anyString(), anyString(), anyLong());
        // A failed dispatch must not leave the robot owned by a session that never reached it.
        when(wire.ready()).thenReturn(true);
        assertDoesNotThrow(() -> service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-two", 1, 0.15)));
    }

    @Test void refusesWhenThePublicationItselfFails() {
        doThrow(new IllegalStateException("MQTT disconnected"))
                .when(wire).publish(anyString(), anyString(), anyLong());
        var error = assertThrows(ApiException.class,
                () -> service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15)));
        assertEquals("TELEOP_UNAVAILABLE", error.code());
    }

    @Test void rejectsRepeatedOrOutOfOrderSequencesWithinASession() {
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 5, 0.15));
        for (long stale : new long[]{5L, 4L, 0L}) {
            var error = assertThrows(ApiException.class,
                    () -> service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", stale, 0.15)));
            assertEquals("TELEOP_SEQUENCE_REPLAY", error.code());
        }
        assertDoesNotThrow(() -> service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 6, 0.15)));
    }

    @Test void onlyOneLiveSessionMayDriveARobot() {
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15));
        var error = assertThrows(ApiException.class,
                () -> service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-two", 1, 0.15)));
        assertEquals(HttpStatus.CONFLICT, error.status());
        assertEquals("TELEOP_SESSION_BUSY", error.code());
        var other = assertThrows(ApiException.class,
                () -> service.dispatchTeleop(2L, HOUSE, drive("web-one", 2, 0.15)));
        assertEquals("TELEOP_SESSION_BUSY", other.code());
    }

    @Test void stopIsAcceptedFromAnyStaleOrForeignSessionAndReleasesOwnership() {
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 5, 0.15));
        // A STOP is never refused for replay, for a foreign session, or because a Mission is running.
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY)).thenReturn(true);
        assertDoesNotThrow(() -> service.dispatchTeleop(ACCOUNT, HOUSE, stop("web-one", 1)));
        assertDoesNotThrow(() -> service.dispatchTeleop(2L, HOUSE, stop("web-two", 0)));
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY)).thenReturn(false);
        // Ownership was released, so a different session may take over immediately.
        assertDoesNotThrow(() -> service.dispatchTeleop(2L, HOUSE, drive("web-two", 1, 0.15)));
    }

    @Test void teleopNeverCompetesWithARunningMission() {
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY)).thenReturn(true);
        var error = assertThrows(ApiException.class,
                () -> service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15)));
        assertEquals(HttpStatus.CONFLICT, error.status());
        assertEquals("ROBOT_BUSY", error.code());
        verify(wire, never()).publish(anyString(), anyString(), anyLong());
    }

    @Test void onlyMissionStatesThatOwnMotionExcludeTeleop() {
        // A QUEUED Mission has sent the Robot nothing, so it is readiness, not motion ownership.
        // PAUSED is included so fire-emergency pause keeps teleop blocked.
        assertEquals(List.of("RUNNING", "PAUSED", "CANCEL_REQUESTED", "RECONCILING"), BUSY);
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15));
        verify(missions).existsByRobotRobotIdAndStatusIn(ROBOT, BUSY);
        verify(wire).publish(eq(settings.teleop()), anyString(), anyLong());
    }

    @Test void aHeldKeyAsksTheDatabaseOnceNotOnEveryFrame() {
        // A remote database cannot answer within one 100 ms frame; Mission start fences instead.
        for (long sequence = 1; sequence <= 5; sequence++) {
            service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-hold", sequence, 0.15));
        }
        verify(missions, times(1)).existsByRobotRobotIdAndStatusIn(ROBOT, BUSY);
        verify(wire, times(5)).publish(eq(settings.teleop()), anyString(), anyLong());
    }

    @Test void aMissionStartingMidPressBlocksTheNextFrameOnTheFastPath() {
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-mid", 1, 0.15));
        assertTrue(service.controlActive(ROBOT), "the session holds the fast-path control window");
        // The Mission starts without the operator releasing the key; the cached admission must not shield it.
        service.missionStarting(ROBOT);
        assertFalse(service.controlActive(ROBOT), "a starting Mission takes the control window away");
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY)).thenReturn(true);
        var error = assertThrows(ApiException.class,
                () -> service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-mid", 2, 0.15)));
        assertEquals(HttpStatus.CONFLICT, error.status());
        assertEquals("ROBOT_BUSY", error.code());
        verify(wire, times(1)).publish(eq(settings.teleop()), anyString(), anyLong());
    }

    @Test void aStopFrameIsStillAcceptedWhileAMissionOwnsMotion() {
        // The recheck must never block the one command that gives motion authority back.
        when(missions.existsByRobotRobotIdAndStatusIn(ROBOT, BUSY)).thenReturn(true);
        service.dispatchTeleop(ACCOUNT, HOUSE, stop("web-stop", 1));
        verify(wire).publish(eq(settings.teleop()), anyString(), anyLong());
        assertFalse(service.controlActive(ROBOT));
    }

    @Test void rejectsVelocityAboveTheHardCeilingAndNonFiniteValues() {
        for (var request : List.of(new TeleopRequest(0.6, 0.0, ROBOT, "web-one", 1L),
                                   new TeleopRequest(0.0, 0.9, ROBOT, "web-one", 1L),
                                   new TeleopRequest(Double.NaN, 0.0, ROBOT, "web-one", 1L),
                                   new TeleopRequest(Double.POSITIVE_INFINITY, 0.0, ROBOT, "web-one", 1L))) {
            var error = assertThrows(ApiException.class, () -> service.dispatchTeleop(ACCOUNT, HOUSE, request));
            assertEquals(HttpStatus.BAD_REQUEST, error.status());
            assertEquals("VELOCITY_LIMIT_EXCEEDED", error.code());
        }
        verify(wire, never()).publish(anyString(), anyString(), anyLong());
    }

    @Test void acceptsTheAngularCeilingOfPointEightRadPerSecond() {
        service.dispatchTeleop(ACCOUNT, HOUSE, new TeleopRequest(0.0, -0.8, ROBOT, "web-turn", 1L));
        assertEquals(-0.8, json.readTree(lastPayload()).path("angular").path("z").asDouble());
    }

    @Test void refusesARobotThatDoesNotBelongToTheHouse() {
        when(robots.findByRobotIdAndHouseHouseId(99L, HOUSE)).thenReturn(Optional.empty());
        var error = assertThrows(ApiException.class, () -> service.dispatchTeleop(
                ACCOUNT, HOUSE, new TeleopRequest(0.15, 0.0, 99L, "web-one", 1L)));
        assertEquals(HttpStatus.NOT_FOUND, error.status());
        assertEquals("ROBOT_NOT_FOUND", error.code());
    }

    @Test void statusStartsPendingAndThenFollowsTheRobotAcknowledgement() {
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15));
        assertEquals("PENDING", service.status(ACCOUNT, HOUSE, "web-one").status());
        service.acceptAck(ack("web-one", 1, true, "ACTIVE"), false, 1);
        var active = service.status(ACCOUNT, HOUSE, "web-one");
        assertTrue(active.accepted());
        assertEquals("ACTIVE", active.status());
        assertEquals(1, active.sequence());
        // An older acknowledgement never overwrites a newer one.
        service.acceptAck(ack("web-one", 0, false, "TELEOP_SESSION_BUSY"), false, 1);
        assertEquals("ACTIVE", service.status(ACCOUNT, HOUSE, "web-one").status());
        service.acceptAck(ack("web-one", 2, false, "NAVIGATION_ACTIVE"), false, 1);
        assertFalse(service.status(ACCOUNT, HOUSE, "web-one").accepted());
        assertEquals("NAVIGATION_ACTIVE", service.status(ACCOUNT, HOUSE, "web-one").status());
    }

    @Test void storesEachSplitTeleopRejectionWithoutChangingTheRequest() {
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15));
        for (var code : java.util.List.of(
                "EXPIRED_TELEOP", "TELEOP_CLOCK_SKEW", "INVALID_TELEOP_VALIDITY_WINDOW", "TELEOP_NOT_READY")) {
            service.acceptAck(ack("web-one", 3, false, code), false, 1);
            var status = service.status(ACCOUNT, HOUSE, "web-one");
            assertFalse(status.accepted());
            assertEquals(code, status.status());
        }
    }

    @Test void discardsAcknowledgementsThatAreRetainedQosZeroOrOffContract() {
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15));
        service.acceptAck(ack("web-one", 1, true, "ACTIVE"), true, 1);
        service.acceptAck(ack("web-one", 1, true, "ACTIVE"), false, 0);
        service.acceptAck("not json".getBytes(java.nio.charset.StandardCharsets.UTF_8), false, 1);
        service.acceptAck(ack("web-unknown", 1, true, "ACTIVE"), false, 1);
        assertEquals("PENDING", service.status(ACCOUNT, HOUSE, "web-one").status());
    }

    @Test void statusIsScopedToTheHouseThatOpenedTheSession() {
        service.dispatchTeleop(ACCOUNT, HOUSE, drive("web-one", 1, 0.15));
        var unknown = assertThrows(ApiException.class, () -> service.status(ACCOUNT, HOUSE, "web-absent"));
        assertEquals("TELEOP_SESSION_NOT_FOUND", unknown.code());
        var foreign = assertThrows(ApiException.class, () -> service.status(ACCOUNT, 99L, "web-one"));
        assertEquals("TELEOP_SESSION_NOT_FOUND", foreign.code());
    }

    @Test void sessionBookkeepingStaysBounded() throws Exception {
        var field = TeleopService.class.getDeclaredField("sessionHouses");
        field.setAccessible(true);
        var sessions = (java.util.Map<?, ?>) field.get(service);
        for (int index = 0; index < 600; index++) {
            service.dispatchTeleop(ACCOUNT, HOUSE, stop("web-" + index, 0));
        }
        assertTrue(sessions.size() <= 256, "sessions retained: " + sessions.size());
    }

    private byte[] ack(String session, long sequence, boolean accepted, String status) {
        var node = json.createObjectNode()
                .put("schemaVersion", 2).put("type", "TELEOP_ACK").put("robotId", "hsmibot")
                .put("sessionId", session).put("sequence", sequence)
                .put("accepted", accepted).put("status", status).put("acceptedAt", "2026-11-06T00:00:00Z");
        return node.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
