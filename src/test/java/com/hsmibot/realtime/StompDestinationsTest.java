package com.hsmibot.realtime;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class StompDestinationsTest {
    @Test void onlyHouseRobotMissionAndAlertTopicsArePublic() {
        assertThat(StompDestinations.parse("/topic/houses/1/missions")).contains(new StompDestinations.Target(1, "missions"));
        assertThat(StompDestinations.parse("/topic/houses/9/robot")).contains(new StompDestinations.Target(9, "robot"));
        assertThat(StompDestinations.parse("/topic/houses/2/alerts")).contains(new StompDestinations.Target(2, "alerts"));
        assertThat(StompDestinations.parse("/topic/houses/3/members")).contains(new StompDestinations.Target(3, "members"));
        assertThat(StompDestinations.parse("/topic/houses/4/recognition")).contains(new StompDestinations.Target(4, "recognition"));
        assertThat(StompDestinations.parse("/topic/houses/1/simulation")).isEmpty();
        assertThat(StompDestinations.parse("/topic/houses/0/robot")).isEmpty();
        assertThat(StompDestinations.parse("/topic/houses/1/missions/extra")).isEmpty();
        assertThat(StompDestinations.parse("/topic/houses/other/robot")).isEmpty();
        assertThat(StompDestinations.topic(3, "robot")).isEqualTo("/topic/houses/3/robot");
    }
}
