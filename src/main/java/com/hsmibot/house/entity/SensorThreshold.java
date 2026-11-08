package com.hsmibot.house.entity;

import com.hsmibot.common.entity.AuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "sensor_threshold")
public class SensorThreshold extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "threshold_id")
    private Long thresholdId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "house_id")
    private House house;

    @Column(name = "sensor_type")
    private String sensorType;

    @Column(name = "metric")
    private String metric;

    @Column(name = "min_value")
    private BigDecimal minValue;

    @Column(name = "max_value")
    private BigDecimal maxValue;

    @Column(name = "warning_value")
    private BigDecimal warningValue;

    @Column(name = "critical_value")
    private BigDecimal criticalValue;

    @Column(name = "unit")
    private String unit;

    /**
     * Recovery band below (GTE) or above (LTE) {@code warning_value}. Null falls back to
     * {@code app.environment.default-hysteresis}; it never creates a hazardous threshold on its own.
     */
    @Column(name = "hysteresis_value")
    private BigDecimal hysteresisValue;

    @Column(name = "severity")
    private String severity;

    @Column(name = "enabled")
    private Boolean enabled;
}
