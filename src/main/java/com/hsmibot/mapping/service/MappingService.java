package com.hsmibot.mapping.service;

import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.house.service.HouseAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import org.yaml.snakeyaml.Yaml;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicReference;
import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class MappingService {
 private final HouseAccess access;private final MapRepository maps;private final ZoneRepository zones;
 private final EndpointRepository endpoints;private final GroupRepository groups;private final GroupMemberRepository members;
 private final MapImportParser parser;private final MapGeometry geometry;private final MapStorage storage;
 private final JsonMapper json;private final Clock clock;private final TransactionTemplate tx;private final JdbcTemplate jdbc;
 public MappingService(HouseAccess access,MapRepository maps,ZoneRepository zones,EndpointRepository endpoints,
   GroupRepository groups,GroupMemberRepository members,MapImportParser parser,MapGeometry geometry,MapStorage storage,
   JsonMapper json,Clock clock,PlatformTransactionManager manager,JdbcTemplate jdbc) {
   this.access=access;this.maps=maps;this.zones=zones;this.endpoints=endpoints;this.groups=groups;this.members=members;
   this.parser=parser;this.geometry=geometry;this.storage=storage;this.json=json;this.clock=clock;this.jdbc=jdbc;
   tx=new TransactionTemplate(manager);tx.setTimeout(60);
 }
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 private RobotMap map(Long id,Long hid,boolean owner){
   access.lock(hid);if(owner)access.owner(id,hid);else access.member(id,hid);
   return maps.findByHouseHouseId(hid).orElseThrow(()->error(404,"MAP_NOT_FOUND","Nhà chưa có Map."));
 }
 private MapView view(RobotMap m) {
   return new MapView(m.getMapId(),m.getHouse().getHouseId(),m.getMapName(),m.getRobotMapKey(),m.getFrameId(),
     m.getStatus(),m.getResolution(),m.getOriginX(),m.getOriginY(),m.getOriginYaw(),m.getWidth(),m.getHeight(),
     "/api/houses/"+m.getHouse().getHouseId()+"/map/image");
 }
 public synchronized MapView importMap(Long id,Long hid,String name,MultipartFile pgm,MultipartFile yaml,MultipartFile ep,MultipartFile zone) {
   if(name==null||name.isBlank()||name.strip().length()>255)throw error(400,"INVALID_REQUEST","Tên Map cần 1–255 ký tự.");
   tx.executeWithoutResult(s->{access.lock(hid);access.owner(id,hid);
     if(maps.findByHouseHouseId(hid).isPresent())throw error(409,"MAP_ALREADY_EXISTS","Nhà đã có Map; không tự thay bản đồ.");
   });
   var parsed=parser.parse(pgm,yaml,ep,zone);var key=new AtomicReference<String>();
   try{
     return tx.execute(s->{
       var h=access.lock(hid);access.owner(id,hid);
       if(maps.findByHouseHouseId(hid).isPresent())throw error(409,"MAP_ALREADY_EXISTS","Nhà đã có Map; không tự thay bản đồ.");
       key.set(storage.write(parsed.files()));var m=parsed.metadata();m.setHouse(h);m.setMapName(name.strip());
       m.setBundleKey(key.get());m.setStatus("READY");m.setCreatedAt(now());m.setUpdatedAt(now());maps.saveAndFlush(m);
       for(var e:parsed.endpoints())insertEndpoint(m,e);
       for(var z:parsed.zones())insertZone(m,z);
       return view(m);
     });
   }catch(RuntimeException failed){
     if(key.get()!=null)try{storage.delete(key.get());}catch(IOException ignored){} // orphan sweep retries after 24h
     throw failed;
   }
 }
 @Transactional public MapView get(Long id,Long hid){return view(map(id,hid,false));}
 @Transactional public MapView rename(Long id,Long hid,MapWrite b){var m=map(id,hid,true);m.setMapName(b.mapName());m.setUpdatedAt(now());return view(maps.save(m));}
 @Transactional public byte[] image(Long id,Long hid){return storage.read(map(id,hid,false).getBundleKey(),"map.png");}
 private Zone zone(RobotMap m,Long zid){
   positive(zid);return zones.findByMapMapIdAndZoneId(m.getMapId(),zid).orElseThrow(()->error(404,"ZONE_NOT_FOUND","Zone không thuộc Map."));
 }
 private Endpoint endpoint(RobotMap m,Long eid){
   positive(eid);return endpoints.findByMapMapIdAndEndpointId(m.getMapId(),eid).orElseThrow(()->error(404,"ENDPOINT_NOT_FOUND","Endpoint không thuộc Map."));
 }
 private EndpointGroup group(RobotMap m,Long gid){
   positive(gid);return groups.findByMapMapIdAndEndpointGroupId(m.getMapId(),gid).orElseThrow(()->error(404,"GROUP_NOT_FOUND","Group không thuộc Map."));
 }
 private void positive(Long n){if(n==null||n<=0)throw error(400,"INVALID_REQUEST","ID phải là số dương.");}
 private List<Point> points(Zone z){
   try{return Arrays.asList(json.readValue(z.getBoundaryData(),Point[].class));}
   catch(RuntimeException bad){throw error(409,"DATA_CONFLICT","Polygon lưu trữ cần được kiểm tra lại.");}
 }
 private ZoneView view(Zone z){return new ZoneView(z.getZoneId(),z.getZoneKey(),z.getZoneName(),z.getFrameId(),z.isWallFollowingEnabled(),points(z));}
 private EndpointView view(Endpoint e){return new EndpointView(e.getEndpointId(),e.getEndpointKey(),e.getEndpointName(),e.getFrameId(),e.getPositionX(),e.getPositionY(),e.getOrientation());}
 private GroupView view(EndpointGroup g){return new GroupView(g.getEndpointGroupId(),g.getGroupName(),g.getDescription(),
   members.findByEndpointGroupEndpointGroupIdOrderBySequenceNo(g.getEndpointGroupId()).stream().map(v->v.getId().getEndpointId()).toList());}
 private void validateZone(RobotMap m,String frame,List<Point> polygon,boolean wall,Long except){
   var p=geometry.validate(m,frame,polygon,wall);
   for(var other:zones.findByMapMapIdOrderByZoneId(m.getMapId()))
     if(!other.getZoneId().equals(except))geometry.disjointInteriors(p,geometry.polygon(points(other)));
 }
 private Zone insertZone(RobotMap m,ZoneCreate b) {
   validateZone(m,b.frameId(),b.polygon(),b.wallFollowingEnabled(),null);
   if(zones.existsByMapMapIdAndZoneKey(m.getMapId(),b.zoneKey()))throw error(409,"DUPLICATE_KEY","Key Zone đã tồn tại.");
   var z=new Zone();z.setMap(m);z.setZoneKey(b.zoneKey());z.setStatus("ACTIVE");z.setCreatedAt(now());
   write(z,new ZoneWrite(b.name(),b.frameId(),b.wallFollowingEnabled(),b.polygon()));return zones.saveAndFlush(z);
 }
 private void write(Zone z,ZoneWrite b){z.setZoneName(b.name());z.setFrameId(b.frameId());z.setWallFollowingEnabled(b.wallFollowingEnabled());
   z.setBoundaryData(json.writeValueAsString(b.polygon()));z.setUpdatedAt(now());}
 private void validateEndpoint(RobotMap m,EndpointWrite b){geometry.frame(m,b.frameId());geometry.bounds(m,new Point(b.x(),b.y()));geometry.number(b.yaw());}
 private Endpoint insertEndpoint(RobotMap m,EndpointCreate b){
   var body=new EndpointWrite(b.name(),b.frameId(),b.x(),b.y(),b.yaw());validateEndpoint(m,body);
   if(endpoints.existsByMapMapIdAndEndpointKey(m.getMapId(),b.endpointKey()))throw error(409,"DUPLICATE_KEY","Key Endpoint đã tồn tại.");
   var e=new Endpoint();e.setMap(m);e.setEndpointKey(b.endpointKey());e.setStatus("ACTIVE");e.setCreatedAt(now());write(e,body);return endpoints.saveAndFlush(e);
 }
 private void write(Endpoint e,EndpointWrite b){e.setEndpointName(b.name());e.setFrameId(b.frameId());e.setPositionX(b.x());e.setPositionY(b.y());e.setOrientation(b.yaw());e.setUpdatedAt(now());}
 @Transactional public List<ZoneView> zones(Long id,Long hid){var m=map(id,hid,false);return zones.findByMapMapIdOrderByZoneId(m.getMapId()).stream().map(this::view).toList();}
 @Transactional public ZoneView zone(Long id,Long hid,Long zid){return view(zone(map(id,hid,false),zid));}
 @Transactional public ZoneView addZone(Long id,Long hid,ZoneCreate b){return view(insertZone(map(id,hid,true),b));}
 @Transactional public ZoneView updateZone(Long id,Long hid,Long zid,ZoneWrite b){
   var m=map(id,hid,true);var z=zone(m,zid);validateZone(m,b.frameId(),b.polygon(),b.wallFollowingEnabled(),zid);write(z,b);return view(zones.saveAndFlush(z));}
 @Transactional public Deleted deleteZone(Long id,Long hid,Long zid){
   var z=zone(map(id,hid,true),zid);
   if(jdbc.queryForObject("select count(*) from robot where current_zone_id=?",Long.class,zid)>0||
     jdbc.queryForObject("select count(*) from mission_event where detected_zone_id=?",Long.class,zid)>0)
     throw error(409,"RESOURCE_IN_USE","Zone đang được robot hoặc sự kiện tham chiếu.");
   zones.delete(z);zones.flush();return new Deleted(zid);
 }
 @Transactional public List<EndpointView> endpoints(Long id,Long hid){var m=map(id,hid,false);return endpoints.findByMapMapIdOrderByEndpointId(m.getMapId()).stream().map(this::view).toList();}
 @Transactional public EndpointView endpoint(Long id,Long hid,Long eid){return view(endpoint(map(id,hid,false),eid));}
 @Transactional public EndpointView addEndpoint(Long id,Long hid,EndpointCreate b){return view(insertEndpoint(map(id,hid,true),b));}
 @Transactional public EndpointView updateEndpoint(Long id,Long hid,Long eid,EndpointWrite b){
   var m=map(id,hid,true);var e=endpoint(m,eid);validateEndpoint(m,b);write(e,b);return view(endpoints.saveAndFlush(e));}
 @Transactional public Deleted deleteEndpoint(Long id,Long hid,Long eid){
   var e=endpoint(map(id,hid,true),eid);if(members.existsByEndpointEndpointId(eid))throw error(409,"RESOURCE_IN_USE","Endpoint đang nằm trong Group.");
   endpoints.delete(e);endpoints.flush();return new Deleted(eid);
 }
 @Transactional public List<GroupView> groups(Long id,Long hid){var m=map(id,hid,false);return groups.findByMapMapIdOrderByEndpointGroupId(m.getMapId()).stream().map(this::view).toList();}
 @Transactional public GroupView group(Long id,Long hid,Long gid){return view(group(map(id,hid,false),gid));}
 @Transactional public GroupView addGroup(Long id,Long hid,GroupWrite b){
   var m=map(id,hid,true);var g=new EndpointGroup();g.setMap(m);g.setGroupName(b.name());g.setDescription(b.description());
   g.setStatus("ACTIVE");g.setCreatedAt(now());g.setUpdatedAt(now());return view(groups.saveAndFlush(g));
 }
 @Transactional public GroupView updateGroup(Long id,Long hid,Long gid,GroupWrite b){
   var g=group(map(id,hid,true),gid);g.setGroupName(b.name());g.setDescription(b.description());g.setUpdatedAt(now());return view(groups.saveAndFlush(g));
 }
 @Transactional public GroupView groupMembers(Long id,Long hid,Long gid,GroupMembers b){
   var m=map(id,hid,true);var g=group(m,gid);
   if(new HashSet<>(b.endpointIds()).size()!=b.endpointIds().size())throw error(400,"INVALID_REQUEST","Endpoint không được lặp trong Group.");
   var selected=b.endpointIds().stream().map(eid->endpoint(m,eid)).toList();
   members.deleteAll(members.findByEndpointGroupEndpointGroupIdOrderBySequenceNo(gid));members.flush();
   for(int i=0;i<selected.size();i++){var v=new EndpointGroupMember();v.setId(new EndpointGroupMemberId(gid,selected.get(i).getEndpointId()));
     v.setEndpointGroup(g);v.setEndpoint(selected.get(i));v.setMapId(m.getMapId());v.setSequenceNo(i);v.setRequired(true);members.save(v);}
   members.flush();return view(g);
 }
 @Transactional public Deleted deleteGroup(Long id,Long hid,Long gid){
   var g=group(map(id,hid,true),gid);members.deleteAll(members.findByEndpointGroupEndpointGroupIdOrderBySequenceNo(gid));members.flush();groups.delete(g);groups.flush();return new Deleted(gid);
 }
 @Transactional public byte[] export(Long id,Long hid){
   var m=map(id,hid,true);var ep=new LinkedHashMap<String,Object>();var zs=new LinkedHashMap<String,Object>();
   for(var e:endpoints.findByMapMapIdOrderByEndpointId(m.getMapId()))
     ep.put(e.getEndpointKey(),Map.of("x",e.getPositionX().doubleValue(),"y",e.getPositionY().doubleValue(),"yaw",e.getOrientation().doubleValue(),"frame_id",e.getFrameId()));
   for(var z:zones.findByMapMapIdOrderByZoneId(m.getMapId())){
     var data=new LinkedHashMap<String,Object>();data.put("frame_id",z.getFrameId());
     data.put("polygon",points(z).stream().map(p->Map.of("x",p.x().doubleValue(),"y",p.y().doubleValue())).toList());
     data.put("wall_following_enabled",z.isWallFollowingEnabled());zs.put(z.getZoneKey(),data);
   }
   try(var out=new ByteArrayOutputStream();var zip=new ZipOutputStream(out)){
     var yaml=new Yaml();
     for(var entry:Map.of("endpoints.yaml",Map.of("map_id",m.getRobotMapKey(),"endpoints",ep),
       "zones.yaml",Map.of("map_id",m.getRobotMapKey(),"zones",zs)).entrySet()){
       zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(yaml.dump(entry.getValue()).getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
     }
     zip.finish();return out.toByteArray();
   }catch(IOException failed){throw error(503,"MAP_STORAGE_UNAVAILABLE","Chưa export được cấu hình.");}
 }
}
