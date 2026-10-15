package com.hsmibot.mapping.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "endpoint_group_member")
public class EndpointGroupMember {

    @EmbeddedId
    private EndpointGroupMemberId id;

    @MapsId("endpointGroupId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "endpoint_group_id")
    private EndpointGroup endpointGroup;

    @MapsId("endpointId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "endpoint_id")
    private Endpoint endpoint;

    @Column(name = "sequence_no")
    private Integer sequenceNo;

    @Column(name = "required")
    private Boolean required;

    @Column(name="map_id",nullable=false)
    private Long mapId;
}
