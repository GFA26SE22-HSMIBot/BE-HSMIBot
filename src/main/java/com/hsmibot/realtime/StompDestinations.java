package com.hsmibot.realtime;

import java.util.Optional;
import java.util.regex.Pattern;

/** Allowed STOMP topics. Clients cannot invent Gazebo or other-house destinations. */
public final class StompDestinations {
    public static final String ROBOT = "robot";
    public static final String MISSIONS = "missions";
    public static final String ALERTS = "alerts";
    public static final String MEMBERS = "members";
    /** Continuous live-camera face recognition labels (not Mission step events). */
    public static final String RECOGNITION = "recognition";
    private static final Pattern TOPIC = Pattern.compile("^/topic/houses/([1-9][0-9]*)/(robot|missions|alerts|members|recognition)$");

    public record Target(long houseId, String channel) {}

    private StompDestinations() {}

    public static String topic(long houseId, String channel) {
        return "/topic/houses/" + houseId + "/" + channel;
    }

    public static Optional<Target> parse(String destination) {
        if (destination == null) return Optional.empty();
        var match = TOPIC.matcher(destination);
        if (!match.matches()) return Optional.empty();
        return Optional.of(new Target(Long.parseLong(match.group(1)), match.group(2)));
    }
}
