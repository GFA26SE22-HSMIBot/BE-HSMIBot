package com.hsmibot.workflow.domain;

public enum StepAction {
    MOVE_TO_POINT, PATROL_ZONE, DOCK, ANALYZE_VISION, READ_ENVIRONMENT,
    CAPTURE_MEDIA, PLAY_AUDIO, PUSH_ALERT, LOG_EVENT, CHECK_IF, WAIT, RECEIVE_COMMAND

    ;

    public static StepAction parse(String value) {
        if (value == null || value.isBlank()) return null;
        try { return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException ignored) { return null; }
    }
}
