package com.hsmibot.alert.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "alert_severity_history")
public class AlertSeverityHistory {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "history_id")
    private Long historyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "alert_id", nullable = false)
    private Alert alert;

    @Column(name = "previous_severity")
    private String previousSeverity;

    @Column(name = "new_severity", nullable = false)
    private String newSeverity;

    @Column(name = "reason", nullable = false, columnDefinition = "text")
    private String reason;

    @Column(name = "source_type")
    private String sourceType;

    @Column(name = "observation_key")
    private String observationKey;

    @Column(name = "changed_at", nullable = false)
    private Instant changedAt = Instant.now();
}
