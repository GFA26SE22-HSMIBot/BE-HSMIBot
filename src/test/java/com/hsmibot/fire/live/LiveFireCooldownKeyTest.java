package com.hsmibot.fire.live;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LiveFireCooldownKeyTest {

    @Test
    void notificationKeyIsRobotScopedNotEpisodeScoped() {
        // Different AI episodes from the same robot must share one notify bucket so bbox drift
        // / look-away cannot mint a second FIRE_DETECTED alert one second later.
        assertThat(LiveFireIngestService.fireIncidentNotifyKey(9))
                .isEqualTo("live-fire:9:fire-incident");
        assertThat(LiveFireIngestService.fireCooldownKey(9, "ep-ff01adf38ecf", "ek-a"))
                .isEqualTo("live-fire:9:fire-incident");
        assertThat(LiveFireIngestService.fireCooldownKey(9, "ep-57c08075a1bb", "ek-b"))
                .isEqualTo(LiveFireIngestService.fireCooldownKey(9, "ep-c81008adca17", "ek-c"));
    }

    @Test
    void differentRobotsStayIsolated() {
        assertThat(LiveFireIngestService.fireIncidentNotifyKey(9))
                .isNotEqualTo(LiveFireIngestService.fireIncidentNotifyKey(10));
    }
}
