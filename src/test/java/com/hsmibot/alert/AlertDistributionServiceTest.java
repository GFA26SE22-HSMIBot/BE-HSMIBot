package com.hsmibot.alert;

import com.hsmibot.account.entity.Account;
import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.repository.*;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.mission.entity.*;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.robot.entity.Robot;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class AlertDistributionServiceTest {
    @Test void distributesOnlyActiveAccountMembersOfRobotHouse() {
        var alerts=mock(AlertRepository.class); var recipients=mock(AlertRecipientRepository.class);
        var members=mock(HouseMemberRepository.class); var events=mock(MissionEventRepository.class);
        var service=new AlertDistributionService(alerts,recipients,members,events,
                mock(com.hsmibot.house.service.HouseAccess.class),
                mock(com.hsmibot.house.service.HousePolicyService.class),
                mock(com.hsmibot.realtime.HouseRealtimePublisher.class),
                null, null, mock(org.springframework.jdbc.core.JdbcTemplate.class),
                mock(com.hsmibot.alert.engine.AlertLocationResolver.class), java.time.Duration.ofMinutes(5));
        var house=new House(); house.setHouseId(10L);
        var robot=new Robot(); robot.setRobotId(7L); robot.setHouse(house);
        var mission=new Mission(); mission.setRobot(robot);
        var event=new MissionEvent(); event.setMissionEventId(5L); event.setMission(mission); event.setEventType("SMOKE"); event.setOccurredAt(java.time.LocalDateTime.now());
        var account=new Account(); account.setAccountId(1L);account.setStatus(com.hsmibot.account.entity.AccountStatus.ACTIVE);account.setEmailVerifiedAt(java.time.Instant.now());
        var active=new HouseMember(); active.setHouse(house); active.setAccount(account); active.setStatus(MemberStatus.ACTIVE);active.setRole(MemberRole.OWNER);
        when(events.findById(5L)).thenReturn(Optional.of(event));
        when(members.findByHouseHouseIdAndStatusAndAccountIsNotNull(10L,MemberStatus.ACTIVE)).thenReturn(List.of(active));
        when(alerts.findByMissionEventMissionEventId(5L)).thenReturn(Optional.empty());
        when(alerts.save(any(Alert.class))).thenAnswer(i -> i.getArgument(0));
        var result=service.distribute(1L,5L);
        assertEquals(10L,result.houseId()); assertEquals(1,result.recipientCount());
        verify(recipients,times(1)).save(any());
    }

    @Test void environmentAlertCooldownSuppressesSameSubjectToken() {
        var alerts=mock(AlertRepository.class); var recipients=mock(AlertRecipientRepository.class);
        var members=mock(HouseMemberRepository.class); var events=mock(MissionEventRepository.class);
        var service=new AlertDistributionService(alerts,recipients,members,events,
                mock(com.hsmibot.house.service.HouseAccess.class),
                mock(com.hsmibot.house.service.HousePolicyService.class),
                mock(com.hsmibot.realtime.HouseRealtimePublisher.class),
                null, null, mock(org.springframework.jdbc.core.JdbcTemplate.class),
                mock(com.hsmibot.alert.engine.AlertLocationResolver.class), java.time.Duration.ofMinutes(5));
        var house=new House(); house.setHouseId(10L);
        var robot=new Robot(); robot.setRobotId(7L); robot.setHouse(house);
        String cooldownKey="live-unknown-person:7:abc";
        var prior=new Alert(); prior.setAlertId(99L); prior.setHouse(house);
        when(alerts.findByDedupeKey(anyString())).thenReturn(Optional.empty());
        when(alerts.findTopByHouseHouseIdAndCooldownKeyAndCreatedAtAfterOrderByCreatedAtDesc(
                eq(10L), eq(cooldownKey), any())).thenReturn(Optional.of(prior));
        when(recipients.countByAlertAlertId(99L)).thenReturn(1);
        var result=service.distributeEnvironmentAlert(robot, "UNKNOWN_PERSON", "WARNING",
                "Phát hiện người lạ", "msg", "dedupe-new", cooldownKey,
                java.time.LocalDateTime.now().plusSeconds(60));
        assertTrue(result.cooldownSuppressed());
        assertEquals(99L, result.alertId());
        verify(alerts, never()).save(any());
        verify(recipients, never()).save(any());
    }
}
