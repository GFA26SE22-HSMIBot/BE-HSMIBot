package com.hsmibot.voice.service;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.MissionStatus;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.voice.api.VoiceCommandDtos;
import com.hsmibot.workflow.dto.WorkflowDtos;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.service.WorkflowService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VoiceCommandMissionExecutionTest {
    @Test
    void createsAndStartsMissionThroughMissionServiceWhenExecutionContextIsProvided() {
        var access = mock(HouseAccess.class);
        var accounts = mock(AccountRepository.class);
        var houses = mock(HouseRepository.class);
        var maps = mock(MapRepository.class);
        var endpoints = mock(EndpointRepository.class);
        var zones = mock(ZoneRepository.class);
        var missions = mock(MissionService.class);
        var workflows = mock(WorkflowService.class);
        var account = new Account();
        account.setAccountId(4L);
        account.setStatus(AccountStatus.ACTIVE);
        account.setEmailVerifiedAt(Instant.now());
        account.setSystemRole(com.hsmibot.account.entity.SystemRole.USER);
        when(accounts.findById(4L)).thenReturn(Optional.of(account));

        var house = new House();
        house.setHouseId(9L);
        house.setStatus("ACTIVE");
        house.setActiveMapId(21L);
        when(houses.findById(9L)).thenReturn(Optional.of(house));
        var map = new RobotMap();
        map.setMapId(21L);
        map.setStatus("READY");
        when(maps.findByMapIdAndHouseHouseId(21L, 9L)).thenReturn(Optional.of(map));
        var endpoint = new Endpoint();
        endpoint.setEndpointId(31L);
        endpoint.setEndpointName("Phòng ngủ 1");
        endpoint.setEndpointKey("EP_PN1_01");
        endpoint.setZoneId(50L);
        endpoint.setStatus("ACTIVE");
        when(endpoints.findByMapMapIdOrderByEndpointId(21L)).thenReturn(List.of(endpoint));
        var zone = mock(Zone.class);
        when(zone.getZoneKey()).thenReturn("PN1");
        when(zones.findByMapMapIdOrderByZoneId(21L)).thenReturn(List.of());
        when(zones.findById(50L)).thenReturn(Optional.of(zone));
        var step = new WorkflowDtos.StepView(91L, "Tuần tra PN1", "NAVIGATE", "PATROL_ZONE", null,
                1, 90, 0, 0, DefinitionStatus.ENABLED, java.util.Map.of("zoneKey", "PN1"), java.util.Map.of(), java.util.Map.of());
        var task = new WorkflowDtos.TaskView(81L, "Tuần tra", "SEQUENCE", null, 1, true,
                DefinitionStatus.ENABLED, List.of(step));
        var workflow = new WorkflowDtos.WorkflowView(12L, 9L, null, 1, null, "Tuần tra PN1", null,
                WorkflowStatus.ACTIVE, false, java.util.Map.of(), null, null, null, null, List.of(task), 21L);
        when(workflows.get(4L, 9L, 12L)).thenReturn(workflow);

        var queued = new MissionDtos.View(71L, 9L, 11L, "Tuần tra Phòng ngủ 1", "QUEUED", "MANUAL",
                LocalDateTime.now(), null, null, null, null);
        var running = new MissionDtos.View(71L, 9L, 11L, "Tuần tra Phòng ngủ 1", "RUNNING", "MANUAL",
                LocalDateTime.now(), LocalDateTime.now(), null, null, null);
        when(missions.create(eq(4L), eq(9L), any(MissionDtos.Create.class))).thenReturn(queued);
        when(missions.transition(4L, 71L, MissionStatus.RUNNING, null)).thenReturn(running);

        var service = new VoiceCommandService(access, accounts, houses, maps, endpoints, zones, missions, workflows);
        var response = service.analyze(4L, 9L,
                new VoiceCommandDtos.Request("tuần tra phòng ngủ 1", false, null, 11L, 12L));

        assertEquals("ACCEPTED", response.status());
        assertEquals("RUNNING", response.executionState());
        assertEquals(71L, response.missionId());
        assertEquals("RUNNING", response.missionStatus());
        verify(missions).create(eq(4L), eq(9L), argThat(create -> create.robotId().equals(11L)
                && create.workflowId().equals(12L) && "MANUAL".equals(create.triggerType())));
        verify(missions).transition(4L, 71L, MissionStatus.RUNNING, null);
    }

    @Test
    void keepsAnalysisOnlyWhenNoWorkflowAndRobotAreProvided() {
        var account = new Account();
        account.setStatus(AccountStatus.ACTIVE);
        account.setEmailVerifiedAt(Instant.now());
        account.setSystemRole(com.hsmibot.account.entity.SystemRole.ADMIN);
        var accounts = mock(AccountRepository.class);
        var houses = mock(HouseRepository.class);
        var maps = mock(MapRepository.class);
        var endpoints = mock(EndpointRepository.class);
        var zones = mock(ZoneRepository.class);
        var missions = mock(MissionService.class);
        var workflows = mock(WorkflowService.class);
        when(accounts.findById(4L)).thenReturn(Optional.of(account));
        var house = new House();
        house.setHouseId(9L);
        house.setStatus("ACTIVE");
        house.setActiveMapId(21L);
        when(houses.findById(9L)).thenReturn(Optional.of(house));
        var map = new RobotMap();
        map.setMapId(21L);
        map.setStatus("READY");
        when(maps.findByMapIdAndHouseHouseId(21L, 9L)).thenReturn(Optional.of(map));
        var endpoint = new Endpoint();
        endpoint.setEndpointId(31L);
        endpoint.setEndpointName("Phòng ngủ 1");
        endpoint.setEndpointKey("EP_PN1_01");
        endpoint.setStatus("ACTIVE");
        when(endpoints.findByMapMapIdOrderByEndpointId(21L)).thenReturn(List.of(endpoint));
        when(zones.findByMapMapIdOrderByZoneId(21L)).thenReturn(List.of());

        var service = new VoiceCommandService(mock(HouseAccess.class), accounts, houses, maps, endpoints, zones, missions, workflows);
        var response = service.analyze(4L, 9L, new VoiceCommandDtos.Request("tuần tra phòng ngủ 1", false, null));

        assertEquals("NOT_DISPATCHED", response.executionState());
        verify(missions).voiceRobotOptions(9L);
        verifyNoMoreInteractions(missions);
    }

    @Test
    void confirmedSpeakerTextCreatesAndStartsVoiceTtsMission() {
        var account = new Account();
        account.setStatus(AccountStatus.ACTIVE);
        account.setEmailVerifiedAt(Instant.now());
        account.setSystemRole(com.hsmibot.account.entity.SystemRole.ADMIN);
        var accounts = mock(AccountRepository.class);
        var houses = mock(HouseRepository.class);
        var missions = mock(MissionService.class);
        when(accounts.findById(4L)).thenReturn(Optional.of(account));
        var house = new House();
        house.setHouseId(9L);
        house.setStatus("ACTIVE");
        when(houses.findById(9L)).thenReturn(Optional.of(house));
        var running = new MissionDtos.View(72L, 9L, 11L, "Phát nội dung qua loa", "RUNNING", "VOICE_TTS",
                LocalDateTime.now(), LocalDateTime.now(), null, null, null);
        when(missions.createVoiceTts(4L, 9L, null, "Xin chào cả nhà.")).thenReturn(running);

        var service = new VoiceCommandService(mock(HouseAccess.class), accounts, houses,
                mock(MapRepository.class), mock(EndpointRepository.class), mock(ZoneRepository.class), missions,
                mock(WorkflowService.class));
        var response = service.analyze(4L, 9L, new VoiceCommandDtos.Request(
                "phát tiếng qua loa robot", true, null, null, null, "  Xin chào cả nhà.  "));

        assertEquals("SPEAK_TEXT", response.intent());
        assertEquals("RUNNING", response.executionState());
        assertEquals(72L, response.missionId());
        assertEquals("Xin chào cả nhà.", response.speechText());
        verify(missions).createVoiceTts(4L, 9L, null, "Xin chào cả nhà.");
    }
}
