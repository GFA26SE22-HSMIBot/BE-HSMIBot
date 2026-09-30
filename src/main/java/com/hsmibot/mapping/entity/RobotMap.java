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
@Table(name = "map")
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

    @Column(name = "resolution")
    private BigDecimal resolution;

    @Column(name = "origin_x")
    private BigDecimal originX;

    @Column(name = "origin_y")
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
}
