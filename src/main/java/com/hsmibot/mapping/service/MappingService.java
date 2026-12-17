package com.hsmibot.mapping.service;

import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.house.service.HouseAccess;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.json.JsonMapper;
import org.yaml.snakeyaml.Yaml;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicReference;
import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class MappingService {
 private static final Pattern ZONE_NUMBER=Pattern.compile("^ZONE_(\\d{1,9})$");
 private static final Pattern ENDPOINT_NUMBER=Pattern.compile("^EP_(\\d{1,9})$");
 /** Dock / exit markers never join a Zone patrol list — only WAYPOINT may. */
 private static final Set<String> NON_PATROL_ENDPOINT_TYPES=Set.of("CHARGER","PARK","EXIT","SAFE");
 private final HouseAccess access;private final MapRepository maps;private final ZoneRepository zones;
 private final EndpointRepository endpoints;private final GroupRepository groups;private final GroupMemberRepository members;
 private final MapImportParser parser;private final MapGeometry geometry;private final MapStorage storage;
 private final KeepOutLookup keepOut;private final JsonMapper json;private final Clock clock;private final TransactionTemplate tx;private final JdbcTemplate jdbc;
 private final com.hsmibot.configsync.service.ConfigurationDocuments configurations;
 private final ActiveMaps activeMaps;
 private final ApplicationEventPublisher events;
 public MappingService(HouseAccess access,MapRepository maps,ZoneRepository zones,EndpointRepository endpoints,
   GroupRepository groups,GroupMemberRepository members,MapImportParser parser,MapGeometry geometry,MapStorage storage,
   KeepOutLookup keepOut,JsonMapper json,Clock clock,PlatformTransactionManager manager,JdbcTemplate jdbc,com.hsmibot.configsync.service.ConfigurationDocuments configurations,
   ActiveMaps activeMaps, ApplicationEventPublisher events) {
   this.events=events;
   this.access=access;this.activeMaps=activeMaps;this.maps=maps;this.zones=zones;this.endpoints=endpoints;this.groups=groups;this.members=members;
   this.parser=parser;this.geometry=geometry;this.storage=storage;this.keepOut=keepOut;this.json=json;this.clock=clock;this.jdbc=jdbc;this.configurations=configurations;
   tx=new TransactionTemplate(manager);tx.setTimeout(60);
 }
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 private RobotMap map(Long id,Long mapId,boolean owner){
   positive(mapId);
   var m=maps.findById(mapId).orElseThrow(()->error(404,"MAP_NOT_FOUND","Không tìm thấy Map."));
   Long houseId=m.getHouse().getHouseId();
   if (owner) {
     access.lock(houseId);
     access.owner(id, houseId);
   } else {
     access.lockForRead(houseId);
     access.member(id, houseId);
   }
   return m;
 }
 private MapView view(RobotMap m) {
   return new MapView(m.getMapId(),m.getHouse().getHouseId(),m.getMapName(),m.getRobotMapKey(),m.getFrameId(),
     m.getStatus(),m.getResolution(),m.getOriginX(),m.getOriginY(),m.getOriginYaw(),m.getWidth(),m.getHeight(),
     "/api/maps/"+m.getMapId()+"/image",activeMaps.imageSha256(m));
 }
 private HouseMapView view(RobotMap m,com.hsmibot.house.entity.House h){
   var counts = countsByMap(List.of(m.getMapId()));
   return view(m, h, counts.getOrDefault(m.getMapId(), new MapCounts(0, 0, 0)));
 }
 private HouseMapView view(RobotMap m,com.hsmibot.house.entity.House h,MapCounts counts){
   var v=view(m);long id=m.getMapId();
   return new HouseMapView(v.mapId(),v.houseId(),v.mapName(),v.robotMapKey(),v.frameId(),v.status(),v.resolution(),v.originX(),v.originY(),
     v.originYaw(),v.width(),v.height(),v.imageUrl(),v.imageSha256(),Objects.equals(h.getActiveMapId(),id),Objects.equals(h.getPreviousActiveMapId(),id),
     counts.zoneCount(),counts.endpointCount(),counts.groupCount());
 }
 private record MapCounts(long zoneCount,long endpointCount,long groupCount) {}
 private Map<Long,MapCounts> countsByMap(List<Long> mapIds){
   if(mapIds.isEmpty())return Map.of();
   String ids=String.join(",",Collections.nCopies(mapIds.size(),"?"));
   String sql="select map_id,sum(zone_count) zone_count,sum(endpoint_count) endpoint_count,sum(group_count) group_count from ("
     +"select map_id,count(*) zone_count,0 endpoint_count,0 group_count from zone where map_id in ("+ids+") group by map_id union all "
     +"select map_id,0 zone_count,count(*) endpoint_count,0 group_count from endpoint where map_id in ("+ids+") group by map_id union all "
     +"select map_id,0 zone_count,0 endpoint_count,count(*) group_count from endpoint_group where map_id in ("+ids+") group by map_id"
     +") map_counts group by map_id";
   List<Object> args=new ArrayList<>(mapIds.size()*3);args.addAll(mapIds);args.addAll(mapIds);args.addAll(mapIds);
   org.springframework.jdbc.core.RowMapper<Map.Entry<Long,MapCounts>> mapper=(rs,row)->Map.entry(rs.getLong("map_id"),new MapCounts(
     rs.getLong("zone_count"),rs.getLong("endpoint_count"),rs.getLong("group_count")));
   return jdbc.query(sql,mapper,args.toArray())
     .stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue));
 }
 /** Every Map of the House, oldest first; selecting one for viewing never changes the Active Map. */
 @Transactional public List<HouseMapView> list(Long id,Long hid){
   var h = access.lockForRead(hid);
   access.member(id, hid);
   var rows=maps.findByHouseHouseIdOrderByMapId(hid);
   var counts=countsByMap(rows.stream().map(RobotMap::getMapId).toList());
   return rows.stream().map(m->view(m,h,counts.getOrDefault(m.getMapId(),new MapCounts(0,0,0)))).toList();
 }
 @Transactional public HouseMapView active(Long id,Long hid){
   var h=access.lockForRead(hid);access.member(id,hid);
   var m=h.getActiveMapId()==null?null:maps.findByMapIdAndHouseHouseId(h.getActiveMapId(),hid).orElse(null);
   if(m==null)throw error(404,"ACTIVE_MAP_NOT_SET","House chưa có Map đang dùng.");
   return view(m,h);
 }
 public synchronized MapView importMap(Long id,Long hid,String name,MultipartFile pgm,MultipartFile yaml,MultipartFile ep,MultipartFile zone) {
   precheckImport(id,hid,name);
   return store(id,hid,name,parser.parse(pgm,yaml,ep,zone));
 }
 /**
  * The same import from an in-memory bundle (Mapping Studio register). It joins a caller's transaction.
  */
 public synchronized MapView importMap(Long id,Long hid,String name,byte[] pgm,byte[] yaml,byte[] ep,byte[] zone) {
   precheckImport(id,hid,name);
   return store(id,hid,name,parser.parse(pgm,yaml,ep,zone));
 }
 private void precheckImport(Long id,Long hid,String name){
   if(name==null||name.isBlank()||name.strip().length()>255)throw error(400,"INVALID_REQUEST","Tên Map cần 1–255 ký tự.");
   tx.executeWithoutResult(s->{access.lock(hid);access.owner(id,hid);});
 }
 /** Import adds a Map to the House (never replaces one) and never changes the Active Map. */
 private MapView store(Long id,Long hid,String name,MapImportParser.Parsed parsed){
   var key=new AtomicReference<String>();
   try{
     return tx.execute(s->{
       var h=access.lock(hid);access.owner(id,hid);var m=parsed.metadata();
       if(maps.existsByHouseHouseIdAndRobotMapKey(hid,m.getRobotMapKey()))
         throw error(409,"MAP_KEY_EXISTS","House đã có Map với robotMapKey '"+m.getRobotMapKey()+"'.");
       key.set(storage.write(parsed.files()));m.setHouse(h);m.setMapName(name.strip());
       m.setImageSha256(ActiveMaps.sha256(parsed.files().get("map.pgm")));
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
 /** Legacy single-Map discovery: the Active Map, else the only Map; 404 MAP_NOT_FOUND or ACTIVE_MAP_NOT_SET. */
 @Transactional public MapView getByHouse(Long id,Long hid){
   var h=access.lockForRead(hid);access.member(id,hid);
   if(h.getActiveMapId()!=null){var active=maps.findByMapIdAndHouseHouseId(h.getActiveMapId(),hid);if(active.isPresent())return view(active.get());}
   var all=maps.findByHouseHouseIdOrderByMapId(hid);
   if(all.isEmpty())throw error(404,"MAP_NOT_FOUND","Nhà chưa có Map.");
   if(all.size()>1)throw error(404,"ACTIVE_MAP_NOT_SET","House có nhiều Map nhưng chưa có Map đang dùng.");
   return view(all.getFirst());
 }
 /** Not read-only: map() takes the House row lock, which PostgreSQL refuses in a read-only transaction. */
 @Transactional public MapDependencies dependencies(Long id,Long mapId){
   return dependencySnapshot(map(id,mapId,false));
 }
 @Transactional public MapView deactivate(Long id,Long mapId,MapStatusWrite body){
   var m=map(id,mapId,true);
   String before=configurations.fingerprint(m);
   if(body==null||body.status()!=MapLifecycleStatus.INACTIVE)throw error(400,"INVALID_MAP_STATUS","Map chỉ hỗ trợ chuyển sang INACTIVE bằng thao tác này.");
   var d=dependencySnapshot(m);
   if(d.activeMissionCount()>0||scalar("select count(*) from robot_configuration_sync where map_id=? and status='SYNCING'",mapId)>0)throw mapInUse("MAP_ACTIVE_USAGE","Map đang được Mission hoặc phiên áp dụng cấu hình sử dụng.",d);
   // The Active Map stays set (never changed without the Robot): navigation then fails closed with ROBOT_MAP_UNAVAILABLE.
   if(d.robotCount()>0&&!Boolean.TRUE.equals(body.detachInactiveRobots()))
     throw mapInUse("MAP_ROBOT_ASSIGNED","Map đang dùng cho Robot của House; hãy kích hoạt Map khác hoặc xác nhận detachInactiveRobots.",d);
   boolean deactivateZones=body.deactivateZones()==null||body.deactivateZones();
   if(d.activeZoneCount()>0&&!deactivateZones)throw mapInUse("MAP_ACTIVE_ZONES","Map còn Zone ACTIVE; hãy xác nhận vô hiệu hóa các Zone.",d);
   lockMapReferences(m.getMapId());
   var locked=dependencySnapshot(m);
   if(locked.activeMissionCount()>0)throw mapInUse("MAP_ACTIVE_USAGE","Mission đang sử dụng Map; hãy dừng hoặc hoàn tất trước.",locked);
   if(locked.activeZoneCount()>0&&!deactivateZones)throw mapInUse("MAP_ACTIVE_ZONES","Map còn Zone ACTIVE; hãy xác nhận vô hiệu hóa các Zone.",locked);
   if(deactivateZones)jdbc.update("update zone set status='INACTIVE',updated_at=? where map_id=? and status='ACTIVE'",now(),m.getMapId());
   m.setStatus("INACTIVE");m.setUpdatedAt(now());configurations.changed(m,before);return view(maps.saveAndFlush(m));
 }
 /** The Active Map stays until another Map is activated; the House lock is held by map(). */
 private void refuseActive(RobotMap m){
   var h=access.lock(m.getHouse().getHouseId());
   if(Objects.equals(h.getActiveMapId(),m.getMapId()))throw error(409,"MAP_ACTIVE","Map đang dùng của House; hãy kích hoạt Map khác trước.");
 }
 /** Never cascades. Deleting the rollback target only clears previous_active_map_id. */
 @Transactional public Deleted deleteMap(Long id,Long mapId){
   var m=map(id,mapId,true);refuseActive(m);var d=dependencySnapshot(m);
   if(blocksDelete(d))throw mapInUse("MAP_IN_USE","Map không thể xóa vì vẫn còn dữ liệu hoặc lịch sử tham chiếu.",d);
   lockMapReferences(m.getMapId());
   var finalCheck=dependencySnapshot(m);
   if(blocksDelete(finalCheck))throw mapInUse("MAP_IN_USE","Map vừa phát sinh hoặc còn dữ liệu tham chiếu; không thể xóa.",finalCheck);
   var h=access.lock(m.getHouse().getHouseId());
   if(Objects.equals(h.getPreviousActiveMapId(),m.getMapId()))h.setPreviousActiveMapId(null);
   String bundle=m.getBundleKey();
   try{maps.flush();maps.delete(m);maps.flush();}
   catch(DataIntegrityViolationException conflict){throw mapInUse("MAP_IN_USE","Database còn foreign key hoặc tham chiếu nghiệp vụ tới Map.",finalCheck);}
   org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){
     @Override public void afterCommit(){try{storage.delete(bundle);}catch(java.io.IOException e){org.slf4j.LoggerFactory.getLogger(MappingService.class).warn("Map {} removed; bundle {} requires manual storage cleanup",mapId,bundle);}}
   });
   return new Deleted(mapId);
 }
 @Transactional public MapView get(Long id,Long mapId){return view(map(id,mapId,false));}
 @Transactional public MapView rename(Long id,Long mapId,MapWrite b){
   var m=map(id,mapId,true);String before=configurations.fingerprint(m);m.setMapName(b.mapName());m.setUpdatedAt(now());
   configurations.changed(m,before);events.publishEvent(new MapLayoutChanged(m.getHouse().getHouseId()));
   return view(maps.save(m));
 }
 @Transactional public MapImage image(Long id,Long mapId,String ifNoneMatch){
   // Always authorize before consulting the validator: a matching private ETag is not an access grant.
   var m=map(id,mapId,false);
   var image = storage.image(m.getBundleKey());
   String etag = image.etag();
   if(matchesIfNoneMatch(ifNoneMatch,etag))return new MapImage(null,etag,true);
   return new MapImage(image.bytes(),etag,false);
 }
 private static boolean matchesIfNoneMatch(String header,String etag){
   if(header==null||header.isBlank())return false;
   for(String candidate:header.split(",")){
     String value=candidate.trim();
     if("*".equals(value))return true;
     if(value.startsWith("W/"))value=value.substring(2).trim();
     if(etag.equals(value))return true;
   }
   return false;
 }
 public record MapImage(byte[] content,String etag,boolean notModified){}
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
 private static boolean blocksDelete(MapDependencies d){
   return d.zoneCount()>0||d.endpointCount()>0||d.groupCount()>0||d.robotCount()>0||d.activeMissionCount()>0||d.historyReferenceCount()>0||d.workflowCount()>0;
 }
 private static final String EXECUTING="('RUNNING','PAUSED','CANCEL_REQUESTED','RECONCILING')";
 /** Robots use a Map only as their House's Active Map; Missions use it through their workflow's Map or the Active Map. */
 private MapDependencies dependencySnapshot(RobotMap m){
   long mapId=m.getMapId();
   long zone=scalar("select count(*) from zone where map_id=?",mapId);
   long activeZone=scalar("select count(*) from zone where map_id=? and status='ACTIVE'",mapId);
   long endpoint=scalar("select count(*) from endpoint where map_id=?",mapId);
   long activeEndpoint=scalar("select count(*) from endpoint where map_id=? and status='ACTIVE'",mapId);
   long group=scalar("select count(*) from endpoint_group where map_id=?",mapId);
   long activeGroup=scalar("select count(*) from endpoint_group where map_id=? and status='ACTIVE'",mapId);
   String robots="from robot r join house h on h.house_id=r.house_id where h.active_map_id=?";
   String missions="from mission mi join robot r on r.robot_id=mi.robot_id join house h on h.house_id=r.house_id left join workflow w on w.workflow_id=mi.workflow_id where mi.status in "+EXECUTING+" and (w.map_id=? or h.active_map_id=?)";
   long robot=scalar("select count(*) "+robots,mapId);
   long activeMission=scalar("select count(*) "+missions,mapId,mapId);
   long history=scalar("select count(*) from mission_event e join zone z on z.zone_id=e.detected_zone_id where z.map_id=?",mapId);
   long workflow=scalar("select count(*) from workflow where map_id=?",mapId);
   var refs=new ArrayList<DependencyReference>();
   refs.addAll(jdbc.query("select r.robot_id,r.robot_name,r.status "+robots+" order by r.robot_id",(rs,n)->new DependencyReference("ROBOT",rs.getLong(1),rs.getString(2),rs.getString(3)),mapId));
   refs.addAll(jdbc.query("select mi.mission_id,mi.mission_name,mi.status "+missions+" order by mi.mission_id",(rs,n)->new DependencyReference("MISSION",rs.getLong(1),rs.getString(2),rs.getString(3)),mapId,mapId));
   return new MapDependencies(mapId,zone,activeZone,endpoint,activeEndpoint,group,activeGroup,robot,activeMission,history,List.copyOf(refs),workflow);
 }
 private void lockMapReferences(Long mapId){
   jdbc.query("select map_id from map where map_id=? for update",(org.springframework.jdbc.core.RowCallbackHandler)rs->{while(rs.next()){}},mapId);
   jdbc.query("select r.robot_id from robot r join house h on h.house_id=r.house_id where h.active_map_id=? for update of r",(org.springframework.jdbc.core.RowCallbackHandler)rs->{while(rs.next()){}},mapId);
   jdbc.query("select mi.mission_id from mission mi join robot r on r.robot_id=mi.robot_id join house h on h.house_id=r.house_id left join workflow w on w.workflow_id=mi.workflow_id where (w.map_id=? or h.active_map_id=?) for update of mi",(org.springframework.jdbc.core.RowCallbackHandler)rs->{while(rs.next()){}},mapId,mapId);
 }
 private long scalar(String sql,Object... values){Long n=jdbc.queryForObject(sql,Long.class,values);return n==null?0:n;}
 private com.hsmibot.common.api.ApiException mapInUse(String code,String message,MapDependencies d){
   return error(409,code,message+" Dependencies: zones="+d.zoneCount()+", endpoints="+d.endpointCount()+", groups="+d.groupCount()+", robots="+d.robotCount()+", activeMissions="+d.activeMissionCount()+", history="+d.historyReferenceCount()+", workflows="+d.workflowCount()+".");
 }
 private List<Point> points(Zone z){
   try{return Arrays.asList(json.readValue(z.getBoundaryData(),Point[].class));}
   catch(RuntimeException bad){throw error(409,"DATA_CONFLICT","Polygon lưu trữ cần được kiểm tra lại.");}
 }
 private ZoneType zoneType(Zone z){try{return z.getZoneType()==null?ZoneType.KEEP_OUT:ZoneType.valueOf(z.getZoneType());}catch(IllegalArgumentException bad){throw error(409,"DATA_CONFLICT","Zone có loại không được hỗ trợ.");}}
 /** Patrol lists belong on SPEED and FREE_SPEED; KEEP_OUT never holds stops. */
 private boolean patrolable(Zone z){var type=zoneType(z);return type==ZoneType.SPEED||type==ZoneType.FREE_SPEED;}
 private EndpointType endpointType(Endpoint e){try{return e.getEndpointType()==null?EndpointType.WAYPOINT:EndpointType.valueOf(e.getEndpointType());}catch(IllegalArgumentException bad){throw error(409,"DATA_CONFLICT","Endpoint có loại không được hỗ trợ.");}}
 private ZoneView view(Zone z){return new ZoneView(z.getZoneId(),z.getZoneKey(),z.getZoneName(),zoneType(z),z.getFrameId(),z.isWallFollowingEnabled(),points(z));}
 private EndpointView view(Endpoint e){
   return view(e, keepOut.inside(e.getMap(), e.getPositionX().doubleValue(), e.getPositionY().doubleValue()));
 }
 private EndpointView view(Endpoint e, boolean blocked){
   return new EndpointView(e.getEndpointId(),e.getEndpointKey(),e.getEndpointName(),endpointType(e),e.getFrameId(),e.getPositionX(),e.getPositionY(),e.getOrientation(),e.getZoneId(),e.getZoneSequenceNo(),
     blocked,blocked?"INSIDE_KEEP_OUT":null);
 }
 private GroupView view(EndpointGroup g){return new GroupView(g.getEndpointGroupId(),g.getGroupName(),g.getDescription(),
   members.findByEndpointGroupEndpointGroupIdOrderBySequenceNo(g.getEndpointGroupId()).stream().map(v->v.getId().getEndpointId()).toList());}
 private void validateZone(RobotMap m,String frame,List<Point> polygon,boolean wall,Long except){
   var p=geometry.validate(m,frame,polygon,wall);
   for(var other:zones.findByMapMapIdOrderByZoneId(m.getMapId()))
     if(!other.getZoneId().equals(except))geometry.disjointInteriors(p,geometry.polygon(points(other)));
 }
 private Zone insertZone(RobotMap m,ZoneCreate b) {
   validateZone(m,b.frameId(),b.polygon(),b.wallFollowingEnabled(),null);
   if(b.zoneKey()==null||b.zoneKey().isBlank())throw error(400,"INVALID_REQUEST","Key Zone là bắt buộc khi import.");
   if(zones.existsByMapMapIdAndZoneKey(m.getMapId(),b.zoneKey()))throw error(409,"DUPLICATE_KEY","Key Zone đã tồn tại.");
   noteIssued(m,ZONE_NUMBER,b.zoneKey(),m.getNextZoneKeyNo(),m::setNextZoneKeyNo);
   var z=new Zone();z.setMap(m);z.setZoneKey(b.zoneKey());z.setZoneType(b.zoneType().name());z.setStatus("ACTIVE");z.setCreatedAt(now());
   write(z,new ZoneWrite(b.name(),b.frameId(),b.wallFollowingEnabled(),b.polygon()));return zones.saveAndFlush(z);
 }
 private void write(Zone z,ZoneWrite b){z.setZoneName(b.name());if(b.zoneType()!=null)z.setZoneType(b.zoneType().name());z.setFrameId(b.frameId());z.setWallFollowingEnabled(b.wallFollowingEnabled());
   z.setBoundaryData(json.writeValueAsString(b.polygon()));z.setUpdatedAt(now());}
 private void validateEndpoint(RobotMap m,EndpointWrite b){geometry.frame(m,b.frameId());geometry.bounds(m,new Point(b.x(),b.y()));geometry.number(b.yaw());}
 private Endpoint insertEndpoint(RobotMap m,EndpointCreate b){
   var body=new EndpointWrite(b.name(),b.frameId(),b.x(),b.y(),b.yaw());validateEndpoint(m,body);
   if(b.endpointKey()==null||b.endpointKey().isBlank())throw error(400,"INVALID_REQUEST","Key Endpoint là bắt buộc khi import.");
   if(endpoints.existsByMapMapIdAndEndpointKey(m.getMapId(),b.endpointKey()))throw error(409,"DUPLICATE_KEY","Key Endpoint đã tồn tại.");
   noteIssued(m,ENDPOINT_NUMBER,b.endpointKey(),m.getNextEndpointKeyNo(),m::setNextEndpointKeyNo);
   var e=new Endpoint();e.setMap(m);e.setEndpointKey(b.endpointKey());e.setEndpointType(b.endpointType().name());e.setStatus("ACTIVE");e.setCreatedAt(now());write(e,body);return endpoints.saveAndFlush(e);
 }
 /** API creates ignore a client key. The counter on the Map only moves forward, so a deleted number is not issued again. */
 private String nextZoneKey(RobotMap m){
   return allocate(m.getNextZoneKeyNo(),key->zones.existsByMapMapIdAndZoneKey(m.getMapId(),key),m::setNextZoneKeyNo,"ZONE_","Zone");
 }
 private String nextEndpointKey(RobotMap m){
   return allocate(m.getNextEndpointKeyNo(),key->endpoints.existsByMapMapIdAndEndpointKey(m.getMapId(),key),m::setNextEndpointKeyNo,"EP_","Endpoint");
 }
 private String allocate(long cursor,java.util.function.Predicate<String> taken,java.util.function.LongConsumer store,String prefix,String label){
   long n=Math.max(1,cursor);
   for(int attempt=0;attempt<100_000;attempt++){
     String key=prefix+String.format("%04d",n);
     n++;
     if(n<=0)throw error(409,"DUPLICATE_KEY","Hết số thứ tự "+label+".");
     if(!taken.test(key)){store.accept(n);return key;}
   }
   throw error(409,"DUPLICATE_KEY","Hết số thứ tự "+label+".");
 }
 /** An imported ZONE_0007 / EP_0007 consumes that number so a later API create does not collide with it. */
 private void noteIssued(RobotMap m,Pattern pattern,String key,long cursor,java.util.function.LongConsumer store){
   var match=pattern.matcher(key);
   if(!match.matches())return;
   long issued=Long.parseLong(match.group(1));
   if(issued>=cursor)store.accept(issued+1);
 }
 private void write(Endpoint e,EndpointWrite b){e.setEndpointName(b.name());if(b.endpointType()!=null)e.setEndpointType(b.endpointType().name());e.setFrameId(b.frameId());e.setPositionX(b.x());e.setPositionY(b.y());e.setOrientation(b.yaw());e.setUpdatedAt(now());}
 @Transactional public List<ZoneView> zones(Long id,Long mapId){var m=map(id,mapId,false);return zones.findByMapMapIdOrderByZoneId(m.getMapId()).stream().map(this::view).toList();}
 @Transactional public ZoneView zone(Long id,Long mapId,Long zid){return view(zone(map(id,mapId,false),zid));}
 @Transactional public ZoneView addZone(Long id,Long mapId,ZoneCreate b){
   var m=map(id,mapId,true);String before=configurations.fingerprint(m);
   var z=insertZone(m,new ZoneCreate(nextZoneKey(m),b.name(),b.zoneType(),b.frameId(),b.wallFollowingEnabled(),b.polygon()));
   releasePatrolEndpointsBlockedByKeepOut(m);configurations.changed(m,before);
   events.publishEvent(new MapLayoutChanged(m.getHouse().getHouseId()));return view(z);}
 @Transactional public ZoneView updateZone(Long id,Long mapId,Long zid,ZoneWrite b){
   var m=map(id,mapId,true);String before=configurations.fingerprint(m);var z=zone(m,zid);validateZone(m,b.frameId(),b.polygon(),b.wallFollowingEnabled(),zid);write(z,b);zones.saveAndFlush(z);
   if(!patrolable(z))unlink(endpoints.findByMapMapIdAndZoneIdOrderByZoneSequenceNo(m.getMapId(),z.getZoneId()));
   releasePatrolEndpointsBlockedByKeepOut(m);configurations.changed(m,before);
   events.publishEvent(new MapLayoutChanged(m.getHouse().getHouseId()));return view(z);}
 @Transactional public Deleted deleteZone(Long id,Long mapId,Long zid){
   var m=map(id,mapId,true);String before=configurations.fingerprint(m);var z=zone(m,zid);
   if(jdbc.queryForObject("select exists(select 1 from robot where current_zone_id=?)"
       + " or exists(select 1 from mission_event where detected_zone_id=?)",Boolean.class,zid,zid))
     throw error(409,"RESOURCE_IN_USE","Zone đang được robot hoặc sự kiện tham chiếu.");
   unlink(endpoints.findByMapMapIdAndZoneIdOrderByZoneSequenceNo(m.getMapId(),zid)); // its Endpoints stay on the Map, outside every Zone
   try{zones.delete(z);zones.flush();}
   catch(DataIntegrityViolationException legacy){throw error(409,"RESOURCE_IN_USE","Zone đang được robot hoặc sự kiện tham chiếu.");}
   configurations.changed(m,before);
   events.publishEvent(new MapLayoutChanged(m.getHouse().getHouseId()));return new Deleted(zid);
 }
 @Transactional public List<EndpointView> zoneEndpoints(Long id,Long mapId,Long zid){
   var m = map(id, mapId, false);
   var rows = endpoints.findByMapMapIdAndZoneIdOrderByZoneSequenceNo(m.getMapId(), zone(m, zid).getZoneId());
   return endpointViews(m, rows);
 }
 /** Replaces the Zone's Endpoints in patrol order. SPEED and FREE_SPEED may hold WAYPOINT stops outside KEEP_OUT. */
 @Transactional public List<EndpointView> setZoneEndpoints(Long id,Long mapId,Long zid,ZoneEndpoints b){
   var m=map(id,mapId,true);var z=zone(m,zid);
   if(!patrolable(z)){
     if(!b.endpointIds().isEmpty())throw error(409,"ZONE_ENDPOINTS_NOT_ALLOWED","Chỉ Zone SPEED/FREE_SPEED được gán Endpoint tuần tra.");
     unlink(endpoints.findByMapMapIdAndZoneIdOrderByZoneSequenceNo(m.getMapId(),z.getZoneId()));
     return List.of();
   }
   if(new HashSet<>(b.endpointIds()).size()!=b.endpointIds().size())throw error(400,"INVALID_REQUEST","Endpoint không được lặp trong Zone.");
   var selected=b.endpointIds().stream().map(eid->endpoint(m,eid)).toList();
   for(var e:selected){
     if(e.getZoneId()!=null&&!e.getZoneId().equals(z.getZoneId()))
       throw error(409,"ENDPOINT_ZONE_CONFLICT","Endpoint '"+e.getEndpointKey()+"' đã thuộc Zone khác; bỏ khỏi Zone đó trước.");
     String type=e.getEndpointType()==null?"WAYPOINT":e.getEndpointType();
     if(NON_PATROL_ENDPOINT_TYPES.contains(type)||!"WAYPOINT".equals(type))
       throw error(409,"ENDPOINT_TYPE_NOT_PATROLABLE","Endpoint '"+e.getEndpointKey()+"' loại "+type+" không được gán vào Zone tuần tra.");
     if(keepOut.inside(m,e.getPositionX().doubleValue(),e.getPositionY().doubleValue()))
       throw error(409,"ENDPOINT_IN_KEEP_OUT","Endpoint '"+e.getEndpointKey()+"' nằm trong Zone cấm vào; không thể tuần tra.");
   }
   // Clear first: two Endpoints never hold one position, even within this transaction.
   unlink(endpoints.findByMapMapIdAndZoneIdOrderByZoneSequenceNo(m.getMapId(),z.getZoneId()));
   for(int i=0;i<selected.size();i++){var e=selected.get(i);e.setZoneId(z.getZoneId());e.setZoneSequenceNo(i+1);e.setUpdatedAt(now());}
   endpoints.saveAllAndFlush(selected);
   return selected.stream().map(this::view).toList();
 }
 private void unlink(List<Endpoint> linked){
   for(var e:linked){e.setZoneId(null);e.setZoneSequenceNo(null);e.setUpdatedAt(now());}
   endpoints.saveAllAndFlush(linked);
 }
 /** Endpoints that fall inside KEEP_OUT keep their Map row but leave any SPEED patrol assignment. */
 private void releasePatrolEndpointsBlockedByKeepOut(RobotMap m){
   var blocked=endpoints.findByMapMapIdOrderByEndpointId(m.getMapId()).stream()
     .filter(e->e.getZoneId()!=null)
     .filter(e->keepOut.inside(m,e.getPositionX().doubleValue(),e.getPositionY().doubleValue()))
     .toList();
   if(!blocked.isEmpty())unlink(blocked);
 }
 @Transactional public List<EndpointView> endpoints(Long id, Long mapId) {
   var m = map(id, mapId, false);
   return endpointViews(m, endpoints.findByMapMapIdOrderByEndpointId(m.getMapId()));
 }
 private List<EndpointView> endpointViews(RobotMap m, List<Endpoint> rows) {
   if (rows.isEmpty()) return List.of();
   var mapZones = zones.findByMapMapIdOrderByZoneId(m.getMapId());
   return rows.stream().map(e -> view(e, keepOut.covering(mapZones,
       e.getPositionX().doubleValue(), e.getPositionY().doubleValue()).isPresent())).toList();
 }
 @Transactional public EndpointView endpoint(Long id,Long mapId,Long eid){return view(endpoint(map(id,mapId,false),eid));}
 @Transactional public EndpointView addEndpoint(Long id,Long mapId,EndpointCreate b){
   var m=map(id,mapId,true);String before=configurations.fingerprint(m);
   var e=insertEndpoint(m,new EndpointCreate(nextEndpointKey(m),b.name(),b.endpointType(),b.frameId(),b.x(),b.y(),b.yaw()));
   configurations.changed(m,before);return view(e);}
 @Transactional public EndpointView updateEndpoint(Long id,Long mapId,Long eid,EndpointWrite b){
   var m=map(id,mapId,true);String before=configurations.fingerprint(m);var e=endpoint(m,eid);validateEndpoint(m,b);write(e,b);
   String type=e.getEndpointType()==null?"WAYPOINT":e.getEndpointType();
   if(e.getZoneId()!=null&&(NON_PATROL_ENDPOINT_TYPES.contains(type)||keepOut.inside(m,e.getPositionX().doubleValue(),e.getPositionY().doubleValue())))
     unlink(List.of(e));
   else endpoints.saveAndFlush(e);
   configurations.changed(m,before);return view(e);}
 @Transactional public Deleted deleteEndpoint(Long id,Long mapId,Long eid){
   var m=map(id,mapId,true);String before=configurations.fingerprint(m);var e=endpoint(m,eid);if(members.existsByEndpointEndpointId(eid))throw error(409,"RESOURCE_IN_USE","Endpoint đang nằm trong Group.");
   endpoints.delete(e);endpoints.flush();configurations.changed(m,before);return new Deleted(eid);
 }
 @Transactional public List<GroupView> groups(Long id,Long mapId){var m=map(id,mapId,false);return groups.findByMapMapIdOrderByEndpointGroupId(m.getMapId()).stream().map(this::view).toList();}
 @Transactional public GroupView group(Long id,Long mapId,Long gid){return view(group(map(id,mapId,false),gid));}
 @Transactional public GroupView addGroup(Long id,Long mapId,GroupWrite b){
   var m=map(id,mapId,true);var g=new EndpointGroup();g.setMap(m);g.setGroupName(b.name());g.setDescription(b.description());
   g.setStatus("ACTIVE");g.setCreatedAt(now());g.setUpdatedAt(now());return view(groups.saveAndFlush(g));
 }
 @Transactional public GroupView updateGroup(Long id,Long mapId,Long gid,GroupWrite b){
   var g=group(map(id,mapId,true),gid);g.setGroupName(b.name());g.setDescription(b.description());g.setUpdatedAt(now());return view(groups.saveAndFlush(g));
 }
 @Transactional public GroupView groupMembers(Long id,Long mapId,Long gid,GroupMembers b){
   var m=map(id,mapId,true);var g=group(m,gid);
   if(new HashSet<>(b.endpointIds()).size()!=b.endpointIds().size())throw error(400,"INVALID_REQUEST","Endpoint không được lặp trong Group.");
   var selected=b.endpointIds().stream().map(eid->endpoint(m,eid)).toList();
   members.deleteAll(members.findByEndpointGroupEndpointGroupIdOrderBySequenceNo(gid));members.flush();
   for(int i=0;i<selected.size();i++){var v=new EndpointGroupMember();v.setId(new EndpointGroupMemberId(gid,selected.get(i).getEndpointId()));
     v.setEndpointGroup(g);v.setEndpoint(selected.get(i));v.setMapId(m.getMapId());v.setSequenceNo(i);v.setRequired(true);members.save(v);}
   members.flush();return view(g);
 }
 @Transactional public Deleted deleteGroup(Long id,Long mapId,Long gid){
   var g=group(map(id,mapId,true),gid);members.deleteAll(members.findByEndpointGroupEndpointGroupIdOrderBySequenceNo(gid));members.flush();groups.delete(g);groups.flush();return new Deleted(gid);
 }
 @Transactional public byte[] export(Long id,Long mapId){
   var m=map(id,mapId,true);var ep=new LinkedHashMap<String,Object>();var zs=new LinkedHashMap<String,Object>();
   for(var e:endpoints.findByMapMapIdOrderByEndpointId(m.getMapId()))
     ep.put(e.getEndpointKey(),Map.of("x",e.getPositionX().doubleValue(),"y",e.getPositionY().doubleValue(),"yaw",e.getOrientation().doubleValue(),"frame_id",e.getFrameId(),"endpoint_type",endpointType(e).name()));
   for(var z:zones.findByMapMapIdOrderByZoneId(m.getMapId())){
     var data=new LinkedHashMap<String,Object>();data.put("frame_id",z.getFrameId());
     data.put("polygon",points(z).stream().map(p->Map.of("x",p.x().doubleValue(),"y",p.y().doubleValue())).toList());
     data.put("zone_type",zoneType(z).name());data.put("wall_following_enabled",z.isWallFollowingEnabled());zs.put(z.getZoneKey(),data);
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
