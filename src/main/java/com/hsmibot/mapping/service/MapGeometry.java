package com.hsmibot.mapping.service;
import com.hsmibot.mapping.dto.MappingDtos.Point;
import com.hsmibot.mapping.entity.RobotMap;
import org.locationtech.jts.geom.*;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.util.List;
import static com.hsmibot.house.service.HouseAccess.error;

@Component
public class MapGeometry {
 private final GeometryFactory factory=new GeometryFactory();
 public void number(BigDecimal n) {
   if(n==null||!Double.isFinite(n.doubleValue())||Math.abs(n.doubleValue())>1e12||n.scale()>18||n.precision()-n.scale()>20)
     throw error(400,"INVALID_MAP_METADATA","Số không hợp lệ hoặc vượt precision được hỗ trợ.");
 }
 public void frame(RobotMap map,String frame) {
   if(!map.getFrameId().equals(frame))throw error(400,"INVALID_MAP_METADATA","Frame không khớp Map.");
 }
 public void bounds(RobotMap map,Point p) {
   number(p.x());number(p.y());
   double dx=p.x().subtract(map.getOriginX()).doubleValue(),dy=p.y().subtract(map.getOriginY()).doubleValue();
   double a=map.getOriginYaw().doubleValue(),c=Math.cos(a),s=Math.sin(a);
   double localX=c*dx+s*dy,localY=-s*dx+c*dy;
   if(localX< -1e-9||localY< -1e-9||localX>map.getWidth()*map.getResolution().doubleValue()+1e-9||
     localY>map.getHeight()*map.getResolution().doubleValue()+1e-9)
     throw error(400,"COORDINATE_OUT_OF_BOUNDS","Tọa độ nằm ngoài Map.");
 }
 public Polygon polygon(List<Point> points) {
   if(points==null||points.size()<3||points.size()>256)throw error(400,"INVALID_POLYGON","Polygon cần 3–256 đỉnh.");
   var coords=new Coordinate[points.size()+1];
   for(int i=0;i<points.size();i++) {
     var p=points.get(i);if(p==null)throw error(400,"INVALID_POLYGON","Đỉnh không hợp lệ.");
     number(p.x());number(p.y());coords[i]=new Coordinate(p.x().doubleValue(),p.y().doubleValue());
     for(int j=0;j<i;j++)if(coords[j].equals2D(coords[i]))throw error(400,"INVALID_POLYGON","Đỉnh không được trùng; không lặp lại đỉnh đầu.");
   }
   coords[points.size()]=new Coordinate(coords[0]);
   var poly=factory.createPolygon(coords);
   if(!poly.isValid()||poly.getArea()<=0)throw error(400,"INVALID_POLYGON","Polygon tự cắt hoặc không có diện tích.");
   return poly;
 }
 public Polygon validate(RobotMap map,String frame,List<Point> points,boolean convex) {
   frame(map,frame);var p=polygon(points);for(var v:points)bounds(map,v);
   if(convex&&!p.equalsTopo(p.convexHull()))throw error(400,"ZONE_NOT_CONVEX","Zone WALL_FOLLOWING phải convex.");
   return p;
 }
 public void disjointInteriors(Polygon a,Polygon b) {
   // DE-9IM interior/interior intersection: rejects overlap, containment and equality, allows boundary contact.
   if(a.relate(b).get(0,0)!=Dimension.FALSE)
     throw error(400,"ZONE_OVERLAP","Zone không được có diện tích chung.");
 }
}
