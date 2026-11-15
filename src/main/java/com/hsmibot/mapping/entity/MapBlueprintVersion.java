package com.hsmibot.mapping.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.time.Instant;

/** Versioned 2D architectural blueprint snapshot drawn 1:1 over a SLAM RobotMap. */
@Entity
@Table(name = "map_blueprint_version")
@Getter
@Setter
@NoArgsConstructor
public class MapBlueprintVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "version_id")
    private Long versionId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "map_id", nullable = false)
    private RobotMap map;

    @Column(name = "house_id", nullable = false)
    private Long houseId;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Column(name = "status", nullable = false, length = 16)
    private String status = "APPLIED";

    @Column(name = "title", length = 120)
    private String title;

    @Column(name = "blueprint_json", nullable = false, columnDefinition = "text")
    private String blueprintJson;

    @Column(name = "created_by_account_id", nullable = false)
    private Long createdByAccountId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
