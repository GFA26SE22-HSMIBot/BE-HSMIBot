package com.hsmibot.mission.route;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Zone rule limits the Backend resolves into each Mission Route Plan. Velocities are maxima, never targets.
 * The Robot still clamps everything to its own Nav2 ceilings (0.25 m/s linear, 0.5 rad/s angular).
 */
@Component
@ConfigurationProperties("app.navigation.policy")
@Getter @Setter
public class NavigationPolicySettings {
    private double normalMaxLinear = 0.20;
    private double normalMaxAngular = 0.50;
    private double restrictedMaxLinear = 0.15;
    /** Default restricted angular ceiling; House settings may lower it after the Robot can enforce rotation. */
    private double restrictedMaxAngular = 0.50;
    /**
     * On after the Pi Gateway accepts optional {@code max_angular} and SPEED-zone rotation below 0.5.
     * Set {@code app.navigation.policy.send-max-angular=false} only for an older Robot.
     */
    private boolean sendMaxAngular = true;
    /** Robot circumradius (0.30 x 0.25 m footprint is 0.195 m), rounded up. */
    private double footprintRadius = 0.20;
    private double localizationTolerance = 0.10;
    /** Off sends no speed_zones (for a Robot that predates them); the plan still records the rules. */
    private boolean enforceSpeedZones = true;

    public double margin() { return footprintRadius + localizationTolerance; }
}
