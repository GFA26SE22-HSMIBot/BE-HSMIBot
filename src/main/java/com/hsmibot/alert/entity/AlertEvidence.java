package com.hsmibot.alert.entity;

import com.hsmibot.media.entity.Media;
import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "alert_evidence")
@IdClass(AlertEvidence.AlertEvidenceId.class)
public class AlertEvidence {

    @Id
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "alert_id", nullable = false)
    private Alert alert;

    @Id
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "media_id", nullable = false)
    private Media media;

    @Column(name = "evidence_role", length = 32, nullable = false)
    private String evidenceRole = "PRIMARY";

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AlertEvidenceId implements Serializable {
        private Long alert;
        private Long media;
    }
}
