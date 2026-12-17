package com.hsmibot.mapping.service;

import com.hsmibot.mapping.dto.MappingDtos.Point;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.ZoneRepository;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * ACTIVE KEEP_OUT Zone coverage for Map goals and Endpoint navigation availability.
 * Same geometry rule as {@link com.hsmibot.navigation.MapGoalValidator}: polygon.covers(point).
 */
@Component
public class KeepOutLookup {
 private final ZoneRepository zones;
 private final MapGeometry geometry;
 private final JsonMapper json;
 private final GeometryFactory factory = new GeometryFactory();

 public KeepOutLookup(ZoneRepository zones, MapGeometry geometry, JsonMapper json) {
  this.zones = zones;
  this.geometry = geometry;
  this.json = json;
 }

 public Optional<Zone> covering(RobotMap map, double x, double y) {
  return covering(zones.findByMapMapIdOrderByZoneId(map.getMapId()), x, y);
 }

 Optional<Zone> covering(List<Zone> mapZones, double x, double y) {
  var point = factory.createPoint(new Coordinate(x, y));
  for (var z : mapZones) {
   if (!"ACTIVE".equals(z.getStatus())) continue;
   if (z.getZoneType() != null && !"KEEP_OUT".equals(z.getZoneType())) continue;
   if (polygon(z).covers(point)) return Optional.of(z);
  }
  return Optional.empty();
 }

 public boolean inside(RobotMap map, double x, double y) {
  return covering(map, x, y).isPresent();
 }

 private org.locationtech.jts.geom.Polygon polygon(Zone z) {
  try {
   return geometry.polygon(Arrays.asList(json.readValue(z.getBoundaryData(), Point[].class)));
  } catch (RuntimeException bad) {
   throw error(409, "DATA_CONFLICT", "Polygon lưu trữ cần được kiểm tra lại.");
  }
 }
}
