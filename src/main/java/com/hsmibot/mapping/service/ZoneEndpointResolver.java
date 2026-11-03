package com.hsmibot.mapping.service;

import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.EndpointRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.*;

/**
 * The Endpoints of a Zone, in patrol order (PATROL_ZONE): the ACTIVE Endpoints assigned to it through
 * PUT /api/maps/{mapId}/zones/{zoneId}/endpoints, by zone_sequence_no. The Zone's polygon plays no part.
 */
@Component @RequiredArgsConstructor
public class ZoneEndpointResolver {
 private final EndpointRepository endpoints;
 public List<Endpoint> endpoints(Zone zone){
   return endpoints.findByMapMapIdAndZoneIdOrderByZoneSequenceNo(zone.getMap().getMapId(),zone.getZoneId()).stream()
     .filter(e->"ACTIVE".equals(e.getStatus())).toList();
 }
}
