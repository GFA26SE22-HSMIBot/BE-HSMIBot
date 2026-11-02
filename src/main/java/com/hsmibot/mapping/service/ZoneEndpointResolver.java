package com.hsmibot.mapping.service;

import com.hsmibot.mapping.dto.MappingDtos.Point;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.EndpointRepository;
import lombok.RequiredArgsConstructor;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Polygon;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * The Endpoints of a Zone, in patrol order (PATROL_ZONE). Interim rule until Zone–Endpoint membership is stored:
 * every ACTIVE Endpoint of the Zone's Map lying inside or on the Zone polygon, in endpointId (creation) order.
 */
@Component @RequiredArgsConstructor
public class ZoneEndpointResolver {
 private final EndpointRepository endpoints;
 private final MapGeometry geometry;
 private final JsonMapper json;
 public List<Endpoint> endpoints(Zone zone){
   Polygon polygon;
   try{polygon=geometry.polygon(Arrays.asList(json.readValue(zone.getBoundaryData(),Point[].class)));}
   catch(RuntimeException bad){throw error(409,"DATA_CONFLICT","Polygon lưu trữ cần được kiểm tra lại.");}
   var factory=polygon.getFactory();
   return endpoints.findByMapMapIdOrderByEndpointId(zone.getMap().getMapId()).stream().filter(e->"ACTIVE".equals(e.getStatus()))
     .filter(e->polygon.covers(factory.createPoint(new Coordinate(e.getPositionX().doubleValue(),e.getPositionY().doubleValue())))).toList();
 }
}
