package com.hsmibot.navigation;

import com.hsmibot.mapping.dto.MappingDtos.Point;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mapping.service.MapGeometry;
import lombok.RequiredArgsConstructor;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.Arrays;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * A pose picked on the House's READY Active Map: same raster, unrotated, inside the image and outside every
 * ACTIVE KEEP_OUT Zone. The Robot still checks FREE space on its own map at admission.
 */
@Component @RequiredArgsConstructor
public class MapGoalValidator {
 public record Goal(RobotMap map,double x,double y,double yaw){}
 private final ActiveMaps activeMaps;
 private final ZoneRepository zones;
 private final MapGeometry geometry;
 private final JsonMapper json;
 private final GeometryFactory points=new GeometryFactory();

 /** Also 409 ROBOT_MAP_MISMATCH when the Robot's live telemetry reports a map other than the House Active Map. */
 public Goal validate(Long houseId,Long robotId,Long mapId,Double x,Double y,Double yaw){
  var goal=validate(houseId,mapId,x,y,yaw);
  activeMaps.requireRobotOn(robotId,goal.map());
  return goal;
 }
 public Goal validate(Long houseId,Long mapId,Double x,Double y,Double yaw){
  var map=activeMaps.ready(houseId);
  if(mapId==null||!mapId.equals(map.getMapId()))throw error(409,"MAP_MISMATCH","Map không phải Map đang dùng của House.");
  if(map.getOriginYaw()==null||map.getOriginYaw().signum()!=0)throw error(409,"MAP_ROTATION_UNSUPPORTED","Map có originYaw khác 0 chưa được hỗ trợ.");
  if(!"map".equals(map.getFrameId()))throw error(409,"NAVIGATION_FRAME_UNSUPPORTED","Map phải thuộc frame map.");
  if(x==null||y==null||yaw==null||!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(yaw))
   throw error(400,"INVALID_REQUEST","x, y, yaw phải là số hữu hạn.");
  double ox=map.getOriginX().doubleValue(),oy=map.getOriginY().doubleValue(),res=map.getResolution().doubleValue();
  if(Math.abs(x)>1000||Math.abs(y)>1000||x<ox||y<oy||x>=ox+map.getWidth()*res||y>=oy+map.getHeight()*res)
   throw error(400,"COORDINATE_OUT_OF_BOUNDS","Tọa độ nằm ngoài Map.");
  var point=points.createPoint(new Coordinate(x,y));
  for(var z:zones.findByMapMapIdOrderByZoneId(map.getMapId())){
   if(!"ACTIVE".equals(z.getStatus())||!(z.getZoneType()==null||"KEEP_OUT".equals(z.getZoneType())))continue;
   Point[] vertices;
   try{vertices=json.readValue(z.getBoundaryData(),Point[].class);}
   catch(RuntimeException bad){throw error(409,"DATA_CONFLICT","Polygon lưu trữ cần được kiểm tra lại.");}
   if(geometry.polygon(Arrays.asList(vertices)).covers(point))
    throw error(409,"GOAL_IN_KEEP_OUT_ZONE","Điểm nằm trong Zone cấm vào '"+z.getZoneKey()+"'.");
  }
  return new Goal(map,x,y,Math.atan2(Math.sin(yaw),Math.cos(yaw)));
 }
}
