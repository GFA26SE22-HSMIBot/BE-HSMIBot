package com.hsmibot.mapping;

import com.hsmibot.mapping.service.*;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.service.*;
import com.hsmibot.house.dto.HouseDtos.*;
import com.hsmibot.auth.service.*;
import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.util.*;
import java.util.zip.*;
import java.io.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("test")
class MappingIntegrationTest {
 @Autowired MappingService service;@Autowired MapImportParser parser;@Autowired MapGeometry geometry;
 @Autowired HouseService houses;@Autowired InvitationService invitations;@Autowired AccountRepository accounts;
 @Autowired ZoneRepository zones;@Autowired EndpointRepository endpoints;@Autowired GroupRepository groups;
 @Autowired GroupMemberRepository groupMembers;@MockitoSpyBean MapRepository maps;@MockitoSpyBean MapStorage storage;
 @Autowired MockMvc mvc;@Autowired JwtService jwt;@Autowired JsonMapper json;@Autowired JdbcTemplate jdbc;
 @MockitoBean EmailService mail;
 static final Path STORAGE=temp();
 static Path temp(){try{return Files.createTempDirectory("hsmibot-map-test-").toRealPath();}catch(IOException e){throw new UncheckedIOException(e);}}
 @DynamicPropertySource static void config(DynamicPropertyRegistry p){
   p.add("app.mapping.storage-root",()->STORAGE.toString());p.add("app.mapping.cleanup-enabled",()->false);p.add("app.face.cleanup-enabled",()->false);
 }
 Long owner,member,outsider,hid;
 @BeforeEach void setup() throws IOException {
   Files.createDirectories(STORAGE);
   owner=account();member=account();outsider=account();hid=houses.create(owner,new HouseWrite("Nhà",null,null)).house().houseId();
   var i=invitations.create(owner,hid,new InviteWrite(accounts.findById(member).orElseThrow().getEmail(),null));invitations.accept(member,i.invitationId());
 }
 Long account(){var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Test");a.setStatus(AccountStatus.ACTIVE);
   a.setEmailVerifiedAt(Instant.now());a.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));a.setUpdatedAt(a.getCreatedAt());return accounts.saveAndFlush(a).getAccountId();}
 static MockMultipartFile file(String name,String content){return new MockMultipartFile(name,name,"application/octet-stream",content.getBytes(StandardCharsets.UTF_8));}
 static MockMultipartFile pgm(){return file("pgmFile","P2\n# fixture\n10 10\n255\n"+("205 ".repeat(100)));}
 static MockMultipartFile yaml(){return file("mapYamlFile","image: map.pgm\nresolution: 1.0\norigin: [-5.0, -5.0, 0.0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n");}
 static MockMultipartFile eps(){return file("endpointsYamlFile","map_id: map_test\nendpoints:\n  EP_START: {x: -2.056, y: -1.79, yaw: 2.757, frame_id: map, endpoint_type: WAYPOINT}\n");}
 static MockMultipartFile zs(){return file("zonesYamlFile","map_id: map_test\nzones: {}\n");}
 Long mapId(Long houseId){return maps.findByHouseHouseIdOrderByMapId(houseId).getFirst().getMapId();}
 MapView imported(){return service.importMap(owner,hid,"Map test",pgm(),yaml(),eps(),zs());}
 List<Point> rectangle(double x,double y,double w,double h){return List.of(point(x,y),point(x+w,y),point(x+w,y+h),point(x,y+h));}
 static Point point(double x,double y){return new Point(BigDecimal.valueOf(x),BigDecimal.valueOf(y));}
 ZoneCreate zone(String key,List<Point> points,boolean wall){return new ZoneCreate(key,key,"map",wall,points);}
 void fails(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,String code){
   assertThatThrownBy(action).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));}
 @Test void importPreservesPrecisionAndOriginalFilesAndProducesPrivatePng() throws Exception {
   var map=imported();assertThat(map.status()).isEqualTo("READY");
   var endpoint=service.endpoints(owner,mapId(hid)).getFirst();assertThat(endpoint.x()).isEqualByComparingTo("-2.056");
   assertThat(endpoint.yaw()).isEqualByComparingTo("2.757");
   var row=maps.findByHouseHouseIdOrderByMapId(hid).getFirst();
   assertThat(storage.read(row.getBundleKey(),"endpoints.yaml")).isEqualTo(eps().getBytes());
   mvc.perform(get("/api/maps/"+mapId(hid)+"/image").header("Authorization","Bearer "+jwt.issue(member)))
     .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(header().string("Cache-Control","no-store"));
   mvc.perform(get("/api/houses/"+hid+"/map").header("Authorization","Bearer "+jwt.issue(member)))
     .andExpect(jsonPath("$.data.bundleKey").doesNotExist()).andExpect(jsonPath("$.data.robotMapKey").value("map_test"));
 }
 @Test void existingMapCannotBeReplacedAndOnlyNameCanChange() {
   var a=imported();fails(this::imported,"MAP_KEY_EXISTS");
   var b=service.rename(owner,mapId(hid),new MapWrite("Tên mới"));
   assertThat(b.mapId()).isEqualTo(a.mapId());assertThat(b.resolution()).isEqualByComparingTo(a.resolution());
 }
 @Test void zoneAndEndpointTypesArePersistedAndExported() throws Exception {
   imported();
   var map=mapId(hid);
   assertThat(service.endpoints(owner,map).getFirst().endpointType()).isEqualTo(EndpointType.WAYPOINT);
   var zone=service.addZone(owner,map,new ZoneCreate("SPEED_ZONE","Tốc độ",ZoneType.SPEED,"map",false,rectangle(-4,-4,1,1)));
   assertThat(zone.zoneType()).isEqualTo(ZoneType.SPEED);
   var endpoint=service.endpoints(owner,map).getFirst();
   var updated=service.updateEndpoint(owner,map,endpoint.endpointId(),new EndpointWrite("Sạc",EndpointType.CHARGER,"map",BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO));
   assertThat(updated.endpointType()).isEqualTo(EndpointType.CHARGER);
   var archive=service.export(owner,map);var contents=new HashMap<String,byte[]>();
   try(var zip=new ZipInputStream(new ByteArrayInputStream(archive))){for(var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry())contents.put(entry.getName(),zip.readAllBytes());}
   assertThat(parser.yaml(contents.get("endpoints.yaml")).toString()).contains("endpoint_type=CHARGER");
   assertThat(parser.yaml(contents.get("zones.yaml")).toString()).contains("zone_type=SPEED");
 }
 /** Phase 1: SAFE endpoints are CRUD-able and synced, but never zone/patrol members. */
 @Test void safeEndpointIsManagedButNotAssignableToPatrolZone() {
   imported();
   var map=mapId(hid);
   var safe=service.addEndpoint(owner,map,new EndpointCreate(null,"Điểm trú",EndpointType.SAFE,"map",
     BigDecimal.valueOf(-1),BigDecimal.valueOf(-1),BigDecimal.ZERO));
   assertThat(safe.endpointType()).isEqualTo(EndpointType.SAFE);
   assertThat(service.endpoints(owner,map).stream().anyMatch(e->e.endpointType()==EndpointType.SAFE)).isTrue();
   var zone=service.addZone(owner,map,new ZoneCreate("PATROL_Z","Tuần tra",ZoneType.SPEED,"map",false,rectangle(-4,-4,2,2)));
   fails(()->service.setZoneEndpoints(owner,map,zone.zoneId(),new ZoneEndpoints(List.of(safe.endpointId()))),
     "SAFE_ENDPOINT_NOT_ASSIGNABLE_TO_ZONE");
   var waypoint=service.addEndpoint(owner,map,new EndpointCreate(null,"Điểm tuần",EndpointType.WAYPOINT,"map",
     BigDecimal.valueOf(-2),BigDecimal.valueOf(-2),BigDecimal.ZERO));
   service.setZoneEndpoints(owner,map,zone.zoneId(),new ZoneEndpoints(List.of(waypoint.endpointId())));
   fails(()->service.updateEndpoint(owner,map,waypoint.endpointId(),new EndpointWrite("Đổi SAFE",EndpointType.SAFE,"map",
     waypoint.x(),waypoint.y(),waypoint.yaw())),"SAFE_ENDPOINT_NOT_ASSIGNABLE_TO_ZONE");
 }
 /** Multiple SAFE, deactivate via delete, mixed types, and group bypass blocked. */
 @Test void multipleSafeEndpointsCoexistWithOtherTypesAndCannotJoinGroups() {
   imported();
   var map=mapId(hid);
   var s1=service.addEndpoint(owner,map,new EndpointCreate(null,"SAFE A",EndpointType.SAFE,"map",
     BigDecimal.valueOf(-1.5),BigDecimal.valueOf(-1.5),BigDecimal.ZERO));
   var s2=service.addEndpoint(owner,map,new EndpointCreate(null,"SAFE B",EndpointType.SAFE,"map",
     BigDecimal.valueOf(-1.2),BigDecimal.valueOf(-1.2),BigDecimal.ONE));
   service.addEndpoint(owner,map,new EndpointCreate(null,"Park",EndpointType.PARK,"map",
     BigDecimal.valueOf(-0.5),BigDecimal.valueOf(-0.5),BigDecimal.ZERO));
   var types=service.endpoints(owner,map).stream().map(EndpointView::endpointType).toList();
   assertThat(types).contains(EndpointType.WAYPOINT,EndpointType.SAFE,EndpointType.PARK);
   assertThat(types.stream().filter(t->t==EndpointType.SAFE).count()).isEqualTo(2);
   var group=service.addGroup(owner,map,new GroupWrite("G",null));
   fails(()->service.groupMembers(owner,map,group.groupId(),new GroupMembers(List.of(s1.endpointId()))),
     "SAFE_ENDPOINT_NOT_ASSIGNABLE_TO_GROUP");
   service.deleteEndpoint(owner,map,s2.endpointId());
   assertThat(service.endpoints(owner,map).stream().filter(e->e.endpointType()==EndpointType.SAFE).map(EndpointView::endpointId))
     .containsExactly(s1.endpointId());
 }
 @Test void ownerOnlyWritesAndOutsiderCannotRead(){
   imported();fails(()->service.get(outsider,mapId(hid)),"HOUSE_ACCESS_DENIED");
   fails(()->service.rename(member,mapId(hid),new MapWrite("Hack")),"HOUSE_OWNER_REQUIRED");
   fails(()->service.addZone(member,mapId(hid),zone("Hack",rectangle(0,0,1,1),false)),"HOUSE_OWNER_REQUIRED");
   fails(()->service.export(member,mapId(hid)),"HOUSE_OWNER_REQUIRED");
   assertThat(service.get(member,mapId(hid)).houseId()).isEqualTo(hid);
 }
 @Test void zonesAllowEdgeAndVertexTouchButRejectOverlapContainmentAndEquality(){
   imported();service.addZone(owner,mapId(hid),zone("A",rectangle(0,0,2,2),false));
   service.addZone(owner,mapId(hid),zone("EDGE",rectangle(2,0,1,2),false));
   service.addZone(owner,mapId(hid),zone("VERTEX",rectangle(-1,-1,1,1),false));
   fails(()->service.addZone(owner,mapId(hid),zone("OVER",rectangle(1,1,2,2),false)),"ZONE_OVERLAP");
   fails(()->service.addZone(owner,mapId(hid),zone("INNER",rectangle(0.5,0.5,0.5,0.5),false)),"ZONE_OVERLAP");
   fails(()->service.addZone(owner,mapId(hid),zone("SAME",rectangle(0,0,2,2),false)),"ZONE_OVERLAP");
 }
 @Test void convexOnlyRequiredForWallFollowingAndInvalidPolygonsRejected(){
   imported();var concave=List.of(point(-4,-4),point(-1,-4),point(-2,-3),point(-1,-1),point(-4,-1));
   var zone=service.addZone(owner,mapId(hid),zone("CONCAVE",concave,false));
   fails(()->service.updateZone(owner,mapId(hid),zone.zoneId(),new ZoneWrite("Concave","map",true,concave)),"ZONE_NOT_CONVEX");
   fails(()->service.addZone(owner,mapId(hid),zone("BOW",List.of(point(0,0),point(2,2),point(0,2),point(2,0)),false)),"INVALID_POLYGON");
   fails(()->service.addZone(owner,mapId(hid),zone("ZERO",List.of(point(0,0),point(1,1),point(2,2)),false)),"INVALID_POLYGON");
 }
 @Test void zoneUpdateCannotOverlapAndStableKeyIsKept(){
   imported();var a=service.addZone(owner,mapId(hid),zone("A",rectangle(0,0,1,1),false));
   var b=service.addZone(owner,mapId(hid),zone("B",rectangle(2,0,1,1),false));
   fails(()->service.updateZone(owner,mapId(hid),b.zoneId(),new ZoneWrite("B","map",false,rectangle(0.5,0,1,1))),"ZONE_OVERLAP");
   assertThat(service.updateZone(owner,mapId(hid),a.zoneId(),new ZoneWrite("Tên mới","map",false,rectangle(0,0,1,1))).zoneKey()).isEqualTo("ZONE_0001");
 }
 @Test void serverIssuesSequentialKeysAndDoesNotReuseDeletedNumbers() {
   imported();var map=mapId(hid);
   var first=service.addZone(owner,map,zone("ignored",rectangle(0,0,1,1),false));
   var second=service.addZone(owner,map,zone("also-ignored",rectangle(2,0,1,1),false));
   assertThat(List.of(first.zoneKey(),second.zoneKey())).containsExactly("ZONE_0001","ZONE_0002");
   service.deleteZone(owner,map,second.zoneId());
   assertThat(service.addZone(owner,map,zone("next",rectangle(2,0,1,1),false)).zoneKey()).isEqualTo("ZONE_0003");
   var door=service.addEndpoint(owner,map,new EndpointCreate("CLIENT","Cửa","map",BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO));
   var dock=service.addEndpoint(owner,map,new EndpointCreate("CLIENT","Sạc","map",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO));
   assertThat(List.of(door.endpointKey(),dock.endpointKey())).containsExactly("EP_0001","EP_0002");
   service.deleteEndpoint(owner,map,dock.endpointId());
   assertThat(service.addEndpoint(owner,map,new EndpointCreate("CLIENT","Mới","map",BigDecimal.ONE,BigDecimal.ZERO,BigDecimal.ZERO)).endpointKey()).isEqualTo("EP_0003");
   assertThat(service.endpoints(owner,map).stream().map(EndpointView::endpointKey)).contains("EP_START");
 }
 @Test void importedNumberedKeyConsumesThatSequenceNumber() {
   var yamlEps=file("endpointsYamlFile","map_id: map_test\nendpoints:\n  EP_0002: {x: 0, y: 0, yaw: 0, frame_id: map, endpoint_type: WAYPOINT}\n");
   service.importMap(owner,hid,"Map test",pgm(),yaml(),yamlEps,zs());
   assertThat(service.addEndpoint(owner,mapId(hid),new EndpointCreate("CLIENT","Tiếp","map",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO)).endpointKey()).isEqualTo("EP_0003");
 }
 @Test void endpointValidationAndKeys() {
   imported();var initial=service.endpoints(owner,mapId(hid)).getFirst();
   assertThat(service.addEndpoint(owner,mapId(hid),new EndpointCreate("EP_START","Test","map",BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO)).endpointKey()).isEqualTo("EP_0001");
   fails(()->service.addEndpoint(owner,mapId(hid),new EndpointCreate("OUT","Test","map",BigDecimal.valueOf(100),BigDecimal.ZERO,BigDecimal.ZERO)),"COORDINATE_OUT_OF_BOUNDS");
   fails(()->service.updateEndpoint(owner,mapId(hid),initial.endpointId(),new EndpointWrite("Name","odom",BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO)),"INVALID_MAP_METADATA");
   assertThat(service.updateEndpoint(owner,mapId(hid),initial.endpointId(),new EndpointWrite("Name","map",BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO)).endpointKey()).isEqualTo("EP_START");
 }
 @Test void groupsMaintainOrderAndTransactionalInvalidUpdatesAndDeletionReferences(){
   imported();var a=service.endpoints(owner,mapId(hid)).getFirst();
   var b=service.addEndpoint(owner,mapId(hid),new EndpointCreate("B","B","map",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO));
   var g=service.addGroup(owner,mapId(hid),new GroupWrite("Nhóm",null));assertThat(g.endpointIds()).isEmpty();
   service.groupMembers(owner,mapId(hid),g.groupId(),new GroupMembers(List.of(b.endpointId(),a.endpointId())));
   fails(()->service.groupMembers(owner,mapId(hid),g.groupId(),new GroupMembers(List.of(a.endpointId(),a.endpointId()))),"INVALID_REQUEST");
   fails(()->service.groupMembers(owner,mapId(hid),g.groupId(),new GroupMembers(List.of(a.endpointId(),Long.MAX_VALUE))),"ENDPOINT_NOT_FOUND");
   assertThat(service.group(owner,mapId(hid),g.groupId()).endpointIds()).containsExactly(b.endpointId(),a.endpointId());
   fails(()->service.deleteEndpoint(owner,mapId(hid),a.endpointId()),"RESOURCE_IN_USE");
   service.deleteGroup(owner,mapId(hid),g.groupId());assertThat(service.endpoint(owner,mapId(hid),a.endpointId()).endpointId()).isEqualTo(a.endpointId());
   service.deleteEndpoint(owner,mapId(hid),a.endpointId());
 }
 @Test void zoneEndpointsKeepTheirPatrolOrderBelongToOneZoneAndAreReleasedWithTheZone() throws Exception {
   imported();var map=mapId(hid);var a=service.endpoints(owner,map).getFirst();
   var b=service.addEndpoint(owner,map,new EndpointCreate("B","B","map",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO));
   var c=service.addEndpoint(owner,map,new EndpointCreate("C","C","map",BigDecimal.ONE,BigDecimal.ZERO,BigDecimal.ZERO));
   var first=service.addZone(owner,map,zone("FIRST",rectangle(0,0,1,1),false));
   var second=service.addZone(owner,map,zone("SECOND",rectangle(2,0,1,1),false));
   assertThat(service.zoneEndpoints(owner,map,first.zoneId())).isEmpty();
   // The Zone's shape is not checked: A lies outside FIRST.
   var set=service.setZoneEndpoints(owner,map,first.zoneId(),new ZoneEndpoints(List.of(c.endpointId(),a.endpointId())));
   assertThat(set).extracting(EndpointView::endpointId).containsExactly(c.endpointId(),a.endpointId());
   assertThat(set).extracting(EndpointView::zoneSequenceNo).containsExactly(1,2);
   assertThat(service.endpoint(owner,map,a.endpointId()).zoneId()).isEqualTo(first.zoneId());
   // A new list replaces the old order; a left-out Endpoint leaves the Zone.
   service.setZoneEndpoints(owner,map,first.zoneId(),new ZoneEndpoints(List.of(a.endpointId(),b.endpointId())));
   assertThat(service.zoneEndpoints(owner,map,first.zoneId())).extracting(EndpointView::endpointId).containsExactly(a.endpointId(),b.endpointId());
   assertThat(service.endpoint(owner,map,c.endpointId())).satisfies(v->{assertThat(v.zoneId()).isNull();assertThat(v.zoneSequenceNo()).isNull();});
   fails(()->service.setZoneEndpoints(owner,map,second.zoneId(),new ZoneEndpoints(List.of(c.endpointId(),b.endpointId()))),"ENDPOINT_ZONE_CONFLICT");
   assertThat(service.zoneEndpoints(owner,map,second.zoneId())).as("nothing changed").isEmpty();
   fails(()->service.setZoneEndpoints(owner,map,first.zoneId(),new ZoneEndpoints(List.of(a.endpointId(),a.endpointId()))),"INVALID_REQUEST");
   fails(()->service.setZoneEndpoints(owner,map,first.zoneId(),new ZoneEndpoints(List.of(Long.MAX_VALUE))),"ENDPOINT_NOT_FOUND");
   fails(()->service.setZoneEndpoints(member,map,first.zoneId(),new ZoneEndpoints(List.of())),"HOUSE_OWNER_REQUIRED");
   assertThat(service.zoneEndpoints(member,map,first.zoneId())).hasSize(2);
   service.deleteZone(owner,map,first.zoneId());
   assertThat(service.endpoint(owner,map,a.endpointId()).zoneId()).as("the Endpoints stay on the Map").isNull();
   mvc.perform(put("/api/maps/"+map+"/zones/"+second.zoneId()+"/endpoints").header("Authorization","Bearer "+jwt.issue(owner))
       .contentType("application/json").content("{\"endpointIds\":["+b.endpointId()+","+a.endpointId()+"]}"))
     .andExpect(status().isOk()).andExpect(jsonPath("$.data[1].endpointId").value(a.endpointId())).andExpect(jsonPath("$.data[1].zoneSequenceNo").value(2));
   var seventeen=java.util.stream.LongStream.rangeClosed(1,17).mapToObj(String::valueOf).collect(java.util.stream.Collectors.joining(","));
   mvc.perform(put("/api/maps/"+map+"/zones/"+second.zoneId()+"/endpoints").header("Authorization","Bearer "+jwt.issue(owner))
       .contentType("application/json").content("{\"endpointIds\":["+seventeen+"]}"))
     .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
   mvc.perform(get("/api/maps/"+map+"/zones/"+second.zoneId()+"/endpoints").header("Authorization","Bearer "+jwt.issue(member)))
     .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
   assertThat(service.setZoneEndpoints(owner,map,second.zoneId(),new ZoneEndpoints(List.of()))).isEmpty();
   assertThat(service.endpoint(owner,map,b.endpointId()).zoneId()).isNull();
 }
 @Test void foreignHouseIdsCannotBeUsedInConfiguration(){
   imported();var other=houses.create(outsider,new HouseWrite("Khác",null,null)).house().houseId();
   service.importMap(outsider,other,"Other",pgm(),yaml(),eps(),zs());
   var foreign=service.endpoints(outsider,mapId(other)).getFirst();
   fails(()->service.endpoint(owner,mapId(hid),foreign.endpointId()),"ENDPOINT_NOT_FOUND");
   var g=service.addGroup(owner,mapId(hid),new GroupWrite("G",null));
   fails(()->service.groupMembers(owner,mapId(hid),g.groupId(),new GroupMembers(List.of(foreign.endpointId()))),"ENDPOINT_NOT_FOUND");
 }
 @Test void exportIsRobotCompatibleAndDoesNotOverwriteOriginal() throws Exception {
   imported();var endpoint=service.endpoints(owner,mapId(hid)).getFirst();
   service.updateEndpoint(owner,mapId(hid),endpoint.endpointId(),new EndpointWrite("Name","map",BigDecimal.ONE,BigDecimal.ZERO,BigDecimal.ZERO));
   var archive=service.export(owner,mapId(hid));var contents=new HashMap<String,byte[]>();
   try(var zip=new ZipInputStream(new ByteArrayInputStream(archive))){for(var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry())contents.put(entry.getName(),zip.readAllBytes());}
   assertThat(contents.keySet()).containsExactlyInAnyOrder("endpoints.yaml","zones.yaml");
   var exported=parser.yaml(contents.get("endpoints.yaml"));assertThat(exported.get("map_id")).isEqualTo("map_test");
   var row=maps.findByHouseHouseIdOrderByMapId(hid).getFirst();assertThat(storage.read(row.getBundleKey(),"endpoints.yaml")).isEqualTo(eps().getBytes());
 }
 @Test void importRejectsInvalidBundleAndDoesNotPersistPartialData(){
   var overlap=file("zonesYamlFile","map_id: map_test\nzones:\n  A: {zone_type: KEEP_OUT, polygon: [{x: 0,y: 0},{x: 3,y: 0},{x: 3,y: 3},{x: 0,y: 3}]}\n  B: {zone_type: KEEP_OUT, polygon: [{x: 1,y: 1},{x: 2,y: 1},{x: 2,y: 2},{x: 1,y: 2}]}\n");
   fails(()->service.importMap(owner,hid,"Bad",pgm(),yaml(),eps(),overlap),"ZONE_OVERLAP");
   assertThat(maps.findByHouseHouseIdOrderByMapId(hid)).isEmpty();
   fails(()->service.importMap(owner,hid,"Bad",pgm(),yaml(),eps(),file("zonesYamlFile","map_id: other\nzones: {}")),"INVALID_MAP_METADATA");
 }
 @Test void metadataFailureRollsBackFileBundle() throws Exception {
   long count;try(var entries=Files.list(STORAGE)){count=entries.count();}
   doThrow(new org.springframework.dao.DataIntegrityViolationException("fixture failure")).when(maps).saveAndFlush(any(RobotMap.class));
   assertThatThrownBy(this::imported).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
   assertThat(maps.findByHouseHouseIdOrderByMapId(hid)).isEmpty();
   try(var entries=Files.list(STORAGE)){assertThat(entries.count()).isEqualTo(count);}
 }
 @Test void concurrentImportsCreateOnlyOneMap() throws Exception {
   var gate=new CountDownLatch(1);
   try(var pool=Executors.newFixedThreadPool(2)){
     Callable<Boolean> task=()->{gate.await();try{imported();return true;}catch(ApiException e){return false;}};
     var a=pool.submit(task);var b=pool.submit(task);gate.countDown();
     assertThat(List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
   }
 }
 @Test void zoneReferencesAreProtected() {
   var m=imported();var z=service.addZone(owner,mapId(hid),zone("Z",rectangle(0,0,1,1),false));
   // Legacy robot.current_zone_id is unmapped but keeps its PostgreSQL foreign key; mirror it here.
   jdbc.execute("alter table robot add column if not exists current_zone_id bigint references zone(zone_id)");
   jdbc.update("insert into robot(house_id,robot_name,current_zone_id) values (?,?,?)",hid,"Fixture",z.zoneId());
   fails(()->service.deleteZone(owner,mapId(hid),z.zoneId()),"RESOURCE_IN_USE");
 }
 @Test void httpMultipartValidationAndBinaryContract() throws Exception {
   mvc.perform(get("/api/houses/"+hid+"/map")).andExpect(status().isUnauthorized());
   mvc.perform(multipart("/api/houses/"+hid+"/map/import").file(pgm()).file(yaml()).file(eps()).file(zs())
     .param("mapName","Test").header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isCreated());
   mvc.perform(get("/api/maps/"+mapId(hid)+"/export").header("Authorization","Bearer "+jwt.issue(owner)))
     .andExpect(status().isOk()).andExpect(content().contentType("application/zip"));
   mvc.perform(post("/api/maps/"+mapId(hid)+"/zones").header("Authorization","Bearer "+jwt.issue(owner))
     .contentType("application/json").content("{}")).andExpect(status().isBadRequest());
 }
 @Test void bundleRemainsUntilExplicitDeletion() throws Exception {
   imported();var row=maps.findByHouseHouseIdOrderByMapId(hid).getFirst();
   assertThat(STORAGE.resolve(row.getBundleKey())).exists();
 }
 @Test void oversizedAndTraversalMetadataFilesAreRejectedBeforePersistence() throws Exception {
   var huge=new MockMultipartFile("pgmFile","map.pgm","application/octet-stream",new byte[MapImportParser.PGM_LIMIT+1]);
   fails(()->service.importMap(owner,hid,"Bad",huge,yaml(),eps(),zs()),"FILE_TOO_LARGE");
   var unsafe=file("mapYamlFile",new String(yaml().getBytes(),StandardCharsets.UTF_8).replace("map.pgm","../../secret.pgm"));
   fails(()->service.importMap(owner,hid,"Bad",pgm(),unsafe,eps(),zs()),"INVALID_MAP_METADATA");
   assertThat(maps.findByHouseHouseIdOrderByMapId(hid)).isEmpty();
 }
 @Test void mapRoutesUseMapIdentityAndAuthorizeThroughItsHouse() throws Exception {
   var m=imported();var base="/api/maps/"+m.mapId();
   assertThat(m.imageUrl()).isEqualTo(base+"/image");
   mvc.perform(get(base)).andExpect(status().isUnauthorized());
   mvc.perform(get(base).header("Authorization","Bearer "+jwt.issue(member)))
     .andExpect(status().isOk()).andExpect(jsonPath("$.data.houseId").value(hid))
     .andExpect(jsonPath("$.data.mapId").value(m.mapId()));
   mvc.perform(get(base+"/zones").header("Authorization","Bearer "+jwt.issue(outsider)))
     .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_ACCESS_DENIED"));
   mvc.perform(put(base).header("Authorization","Bearer "+jwt.issue(member))
     .contentType("application/json").content("{\"mapName\":\"Denied\"}"))
     .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
   mvc.perform(get("/api/maps/"+Long.MAX_VALUE).header("Authorization","Bearer "+jwt.issue(owner)))
     .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MAP_NOT_FOUND"));
   mvc.perform(get("/api/maps/0").header("Authorization","Bearer "+jwt.issue(owner)))
     .andExpect(status().isBadRequest());
   var otherHouse=houses.create(owner,new HouseWrite("Other",null,null)).house().houseId();
   var other=service.importMap(owner,otherHouse,"Other",pgm(),yaml(),eps(),zs());
   var zone=service.addZone(owner,other.mapId(),zone("OTHER",rectangle(0,0,1,1),false));
   var ep=service.endpoints(owner,other.mapId()).getFirst();
   var group=service.addGroup(owner,other.mapId(),new GroupWrite("Other",null));
   for(var suffix:List.of("/zones/"+zone.zoneId(),"/endpoints/"+ep.endpointId(),"/endpoint-groups/"+group.groupId()))
     mvc.perform(delete(base+suffix).header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isNotFound());
   assertThat(service.zone(owner,other.mapId(),zone.zoneId()).zoneId()).isEqualTo(zone.zoneId());
 }
 @Test void zoneHttpLifecycleAndOldRoutesAreRemoved() throws Exception {
   var m=imported();var base="/api/maps/"+m.mapId();var token="Bearer "+jwt.issue(owner);
   String body=json.writeValueAsString(zone("HTTP",rectangle(0,0,1,1),false));
   var result=mvc.perform(post(base+"/zones").header("Authorization",token).contentType("application/json").content(body))
     .andExpect(status().isCreated()).andReturn();
   long zid=json.readTree(result.getResponse().getContentAsString()).path("data").path("zoneId").asLong();
   assertThat(zones.findById(zid).orElseThrow().getMap().getMapId()).isEqualTo(m.mapId());
   mvc.perform(get(base+"/zones/"+zid).header("Authorization",token)).andExpect(status().isOk());
   mvc.perform(put(base+"/zones/"+zid).header("Authorization",token).contentType("application/json")
     .content(json.writeValueAsString(new ZoneWrite("Renamed","map",false,rectangle(0,0,1,1)))))
     .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("Renamed"));
   mvc.perform(delete(base+"/zones/"+zid).header("Authorization",token)).andExpect(status().isOk());
   mvc.perform(get(base+"/zones/"+zid).header("Authorization",token)).andExpect(status().isNotFound());
   for(var suffix:List.of("/zones","/endpoints","/endpoint-groups","/image","/export"))
     mvc.perform(get("/api/houses/"+hid+"/map"+suffix).header("Authorization",token)).andExpect(status().isNotFound());
   mvc.perform(put("/api/houses/"+hid+"/map").header("Authorization",token).contentType("application/json")
     .content("{\"mapName\":\"Old\"}")).andExpect(status().isMethodNotAllowed());
 }
 @Test void mappingOpenApiUsesExplicitMapParametersAndKeepsHouseDiscovery() throws Exception {
   var response=mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
   var paths=json.readTree(response.getResponse().getContentAsString()).path("paths");
   assertThat(paths.path("/api/houses/{houseId}/map").has("get")).isTrue();
   assertThat(paths.path("/api/houses/{houseId}/map").has("put")).isFalse();
   assertThat(paths.path("/api/houses/{houseId}/map/import").has("post")).isTrue();
   for(var suffix:List.of("","/image","/export","/zones","/zones/{zoneId}","/endpoints","/endpoints/{endpointId}","/endpoint-groups","/endpoint-groups/{groupId}","/endpoint-groups/{groupId}/members")) {
     var path=paths.path("/api/maps/{mapId}"+suffix);assertThat(path.isMissingNode()).isFalse();
     for(var op:path.properties()) {
       assertThat(op.getValue().path("security").get(0).has("bearerAuth")).isTrue();
       var names=new ArrayList<String>();for(var param:op.getValue().path("parameters"))names.add(param.path("name").asText());
       assertThat(names).contains("mapId").doesNotContain("houseId","jwt");
     }
     if(!suffix.isEmpty())assertThat(paths.has("/api/houses/{houseId}/map"+suffix)).isFalse();
   }
   mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());
 }
 @AfterAll static void cleanup() throws IOException {
   if(Files.exists(STORAGE))try(var files=Files.walk(STORAGE)){for(var p:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
 }
}
