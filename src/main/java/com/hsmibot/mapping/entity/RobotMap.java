package com.hsmibot.mapping.entity;

import com.hsmibot.common.entity.AuditableEntity;
import com.hsmibot.house.entity.House;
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
@Table(name = "map", uniqueConstraints = @jakarta.persistence.UniqueConstraint(name = "uq_map_house_key", columnNames = {"house_id", "robot_map_key"}))
public class RobotMap extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "map_id")
    private Long mapId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "house_id")
    private House house;

    @Column(name = "map_name")
    private String mapName;

    @Column(name = "map_version")
    private String mapVersion;

    @Column(name = "map_type")
    private String mapType;

    @Column(name = "map_file_path")
    private String mapFilePath;

    @Column(name = "map_image_url")
    private String mapImageUrl;

    @Column(name = "resolution", precision=38, scale=18)
    private BigDecimal resolution;

    @Column(name = "origin_x", precision=38, scale=18)
    private BigDecimal originX;

    @Column(name = "origin_y", precision=38, scale=18)
    private BigDecimal originY;

    @Column(name = "width")
    private Integer width;

    @Column(name = "height")
    private Integer height;

    @Column(name = "floor_number")
    private Integer floorNumber;

    @Column(name = "room_number")
    private Integer roomNumber;

    @Column(name = "status")
    private String status;

    @Column(name="robot_map_key",nullable=false)
    private String robotMapKey;
    @Column(name="frame_id",nullable=false)
    private String frameId;
    @Column(name="origin_yaw",precision=38,scale=18,nullable=false)
    private BigDecimal originYaw;
    @Column(name="bundle_key",nullable=false,unique=true)
    private String bundleKey;

    @Column(name="configuration_version", nullable=false)
    private long configurationVersion = 1;

    /** Next number for a server-issued {@code ZONE_0001} key. Never decreases. */
    @Column(name="next_zone_key_no", nullable=false)
    private long nextZoneKeyNo = 1;

    /** Next number for a server-issued {@code EP_0001} key. Never decreases. */
    @Column(name="next_endpoint_key_no", nullable=false)
    private long nextEndpointKeyNo = 1;

    /** SHA-256 (lowercase hex) of the stored PGM; the identity the Robot verifies on APPLY_MAP. Null until known. */
    @Column(name="image_sha256", length=64)
    private String imageSha256;

    /** Applied 2D architectural floorplan blueprint JSON aligned 1:1 with the SLAM raster. */
    @Column(name="blueprint_data", columnDefinition="text")
    private String blueprintData;
}
