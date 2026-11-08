package com.hsmibot.configsync;

import com.hsmibot.configsync.api.ConfigurationSyncDtos.*;
import com.hsmibot.configsync.service.*;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mapping.service.MapStorage;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.type.TypeReference;
import java.nio.file.*;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Backend projection compared with the exact snapshot consumed by Robot tests and Web status fixture. */
class ConfigurationContractTest {
 @Test void projectionHashesAndRobotAckMatchCanonicalContract() throws Exception {
  var json=JsonMapper.builder().build();var root=json.readTree(Files.readString(Path.of("docs/contracts/config-sync-v1/snapshot.json")));
  var config=root.path("configuration");var meta=config.path("map");
  var m=new RobotMap();m.setMapId(3L);m.setMapName(meta.path("mapName").asText());m.setRobotMapKey(meta.path("mapKey").asText());m.setStatus("READY");m.setFrameId("map");m.setResolution(new BigDecimal(meta.path("resolution").asText()));m.setOriginX(new BigDecimal(meta.path("origin").get(0).asText()));m.setOriginY(new BigDecimal(meta.path("origin").get(1).asText()));m.setOriginYaw(BigDecimal.ZERO);m.setWidth(meta.path("width").asInt());m.setHeight(meta.path("height").asInt());m.setBundleKey("fixture");
  var zr=mock(ZoneRepository.class);var er=mock(EndpointRepository.class);var storage=mock(MapStorage.class);
  var z=config.path("zones").get(0);var zone=new Zone();zone.setZoneId(11L);zone.setMap(m);zone.setZoneKey(z.path("key").asText());zone.setZoneName(z.path("name").asText());zone.setZoneType("SPEED");zone.setFrameId("map");zone.setStatus("ACTIVE");zone.setBoundaryData(z.path("polygon").toString());
  var e=config.path("endpoints").get(0);var ep=new Endpoint();ep.setEndpointId(21L);ep.setMap(m);ep.setEndpointKey(e.path("key").asText());ep.setEndpointName(e.path("name").asText());ep.setEndpointType("WAYPOINT");ep.setFrameId("map");ep.setStatus("ACTIVE");ep.setPositionX(new BigDecimal(e.path("x").asText()));ep.setPositionY(new BigDecimal(e.path("y").asText()));ep.setOrientation(BigDecimal.ZERO);
  when(zr.findByMapMapIdOrderByZoneId(3L)).thenReturn(List.of(zone));when(er.findByMapMapIdOrderByEndpointId(3L)).thenReturn(List.of(ep));
  for(var name:List.of("map.yaml","map.pgm"))when(storage.read("fixture",name)).thenReturn(name.equals("map.yaml") ? Files.readString(Path.of("src/test/resources/config-sync",name)).replace("\r\n", "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8) : Files.readAllBytes(Path.of("src/test/resources/config-sync",name)));
  var docs=new ConfigurationDocuments(zr,er,storage,json);var built=docs.snapshotDefinition(m);
  var expected=json.readValue(config.toString(),new TypeReference<Map<String,Object>>(){});
  assertThat(docs.encode(built)).isEqualTo(docs.encode(expected));
  assertThat(ConfigurationDocuments.sha(docs.encode(built))).isEqualTo(root.path("configurationHash").asText());
  var request=json.readValue(Files.readString(Path.of("docs/contracts/config-sync-v1/request.json")),Pending.class);
  assertThat(ConfigurationDocuments.sha(Files.readAllBytes(Path.of("docs/contracts/config-sync-v1/snapshot.json")))).isEqualTo(request.snapshotSha256());
  var ack=json.readValue(Files.readString(Path.of("docs/contracts/config-sync-v1/ack.json")),Ack.class);
  assertThat(ack.requestId()).isEqualTo(request.requestId());assertThat(ack.appliedVersion()).isEqualTo(request.configVersion());
  var status=json.readValue(Files.readString(Path.of("docs/contracts/config-sync-v1/status.json")),StatusResponse.class);
  assertThat(status.data().desiredVersion()).isEqualTo(ack.configVersion());assertThat(status.data().pendingRequestId()).isEqualTo(request.requestId());
 }
}
