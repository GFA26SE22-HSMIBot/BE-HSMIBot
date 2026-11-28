package com.hsmibot.mapping.entity;

/**
 * Map endpoint kinds. {@link #SAFE} is an emergency-retreat candidate only: it is synced to the robot
 * via configuration sync but must not be assigned to a patrol zone or chosen as a MOVE_TO_POINT /
 * DOCK mission target.
 */
public enum EndpointType {
    WAYPOINT,
    CHARGER,
    PARK,
    SAFE;

    /** Patrol-zone membership is only for ordinary waypoints (and historically CHARGER/PARK if forced). SAFE never. */
    public boolean assignableToPatrolZone() {
        return this != SAFE;
    }

    /** User/mission MOVE_TO_POINT may target WAYPOINT/CHARGER/PARK, never SAFE. */
    public boolean missionMoveToPointAllowed() {
        return this != SAFE;
    }

    public static EndpointType parse(String raw) {
        return valueOf(raw);
    }

    public static boolean isSafe(String raw) {
        return "SAFE".equals(raw);
    }
}
