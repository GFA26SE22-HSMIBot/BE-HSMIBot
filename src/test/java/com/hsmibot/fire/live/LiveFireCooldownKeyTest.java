package com.hsmibot.fire.live;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LiveFireCooldownKeyTest {

    @Test
    void usesEpisodeIdWhenPresent() {
        assertThat(LiveFireIngestService.fireCooldownKey(7, false, "ep-1", "ek-a"))
                .isEqualTo("live-fire:7:fire:ep-1");
        assertThat(LiveFireIngestService.fireCooldownKey(7, true, "ep-2", "ek-b"))
                .isEqualTo("live-fire:7:smoke:ep-2");
    }

    @Test
    void fallsBackToEventKeyNotSharedNaBucket() {
        assertThat(LiveFireIngestService.fireCooldownKey(7, false, null, "evt-1"))
                .isEqualTo("live-fire:7:fire:ek:evt-1");
        assertThat(LiveFireIngestService.fireCooldownKey(7, false, "  ", "evt-2"))
                .isEqualTo("live-fire:7:fire:ek:evt-2");
        assertThat(LiveFireIngestService.fireCooldownKey(7, false, null, "evt-1"))
                .isNotEqualTo(LiveFireIngestService.fireCooldownKey(7, false, null, "evt-2"));
        assertThat(LiveFireIngestService.fireCooldownKey(7, false, null, "evt-1"))
                .doesNotContain(":na");
    }
}
