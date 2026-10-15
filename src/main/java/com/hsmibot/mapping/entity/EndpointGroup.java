package com.hsmibot.mapping.entity;

import com.hsmibot.common.entity.AuditableEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "endpoint_group")
public class EndpointGroup extends AuditableEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "endpoint_group_id")
    private Long endpointGroupId;

    @Column(name = "group_name")
    private String groupName;

    @Column(name = "group_type")
    private String groupType;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "status")
    private String status;

    @jakarta.persistence.ManyToOne(fetch=jakarta.persistence.FetchType.LAZY)
    @jakarta.persistence.JoinColumn(name="map_id",nullable=false)
    private RobotMap map;
}
