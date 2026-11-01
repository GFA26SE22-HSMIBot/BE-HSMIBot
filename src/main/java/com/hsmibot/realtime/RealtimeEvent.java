package com.hsmibot.realtime;

import java.time.Instant;
import java.util.Map;

/** Push payload for Web/Mobile. Not an MQTT envelope and not a REST command. */
public record RealtimeEvent(
        String eventId,
        String eventType,
        Instant timestamp,
        Long houseId,
        Long missionId,
        Long robotId,
        Map<String, Object> data) {}
