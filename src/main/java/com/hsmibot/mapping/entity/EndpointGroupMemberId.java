package com.hsmibot.mapping.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;

@Getter
@Setter
@EqualsAndHashCode
@NoArgsConstructor
@AllArgsConstructor
@Embeddable
public class EndpointGroupMemberId implements Serializable {

    @Column(name = "endpoint_group_id")
    private Long endpointGroupId;

    @Column(name = "endpoint_id")
    private Long endpointId;
}
