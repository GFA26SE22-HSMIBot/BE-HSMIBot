package com.hsmibot.configsync;

import com.hsmibot.configsync.api.ConfigurationSyncDtos.Pending;
import com.hsmibot.configsync.service.*;
import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mapping.service.MapStorage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.*;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class ConfigurationNotificationTest {
 @Test void disconnectedWireDoesNotConsumeRequestAndPublicationIsSmallNonMotionContract() throws Exception {
  var service=mock(ConfigurationSyncService.class);var wire=mock(MqttWire.class);var settings=new MqttSettings();var json=JsonMapper.builder().build();
  var docs=new ConfigurationDocuments(mock(ZoneRepository.class),mock(EndpointRepository.class),mock(MapStorage.class),json);
  var publisher=new ConfigurationSyncNotifier(service,docs,wire,settings);
  publisher.notifyPending();verifyNoInteractions(service);
  var request=json.readValue(Files.readString(Path.of("docs/contracts/config-sync-v1/request.json")),Pending.class);
  when(wire.ready()).thenReturn(true);when(service.notifications()).thenReturn(List.of(request));publisher.notifyPending();
  var payload=ArgumentCaptor.forClass(String.class);verify(wire).publish(eq(settings.getTopicPrefix()+"/config-sync/requests"),payload.capture(),eq(30L));
  assertThat(json.readTree(payload.getValue())).isEqualTo(json.readTree(Files.readString(Path.of("docs/contracts/config-sync-v1/notification.json"))));
  assertThat(payload.getValue()).doesNotContain("endpoints","password","secret","COMMAND");
 }
}
