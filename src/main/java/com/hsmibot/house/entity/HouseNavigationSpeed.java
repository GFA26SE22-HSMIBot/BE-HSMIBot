package com.hsmibot.house.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "house_navigation_speed")
public class HouseNavigationSpeed {
    @Id
    @Column(name = "house_id")
    private Long houseId;

    @Column(name = "normal_max_linear", nullable = false)
    private double normalMaxLinear;

    @Column(name = "normal_max_angular", nullable = false)
    private double normalMaxAngular;

    @Column(name = "restricted_max_linear", nullable = false)
    private double restrictedMaxLinear;

    @Column(name = "restricted_max_angular", nullable = false)
    private double restrictedMaxAngular;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
