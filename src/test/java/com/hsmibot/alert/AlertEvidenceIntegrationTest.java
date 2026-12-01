package com.hsmibot.alert;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.api.AlertResponse;
import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertEvidence;
import com.hsmibot.alert.entity.AlertSeverityHistory;
import com.hsmibot.alert.repository.AlertEvidenceRepository;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.repository.AlertSeverityHistoryRepository;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.alert.service.AlertService;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.robot.mqtt.enabled=false",
        "app.schedule.enabled=false",
        "app.auth.allow-account-header=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AlertEvidenceIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired AccountRepository accounts;
    @Autowired HouseRepository houses;
    @Autowired HouseMemberRepository members;
    @Autowired RobotRepository robots;
    @Autowired AlertRepository alerts;
    @Autowired AlertRecipientRepository recipients;
    @Autowired AlertEvidenceRepository evidenceRepo;
    @Autowired AlertSeverityHistoryRepository severityHistoryRepo;
    @Autowired MediaRepository mediaRepo;
    @Autowired AlertDistributionService distributionService;
    @Autowired AlertService alertService;
    @Autowired PlatformTransactionManager txManager;

    private Long ownerId;
    private Long houseId;
    private Robot robot;

    @BeforeEach
    void setUp() {
        new TransactionTemplate(txManager).execute(tx -> {
            evidenceRepo.deleteAll();
            recipients.deleteAll();
            alerts.deleteAll();
            mediaRepo.deleteAll();

            var acc = new Account();
            acc.setEmail("owner-" + System.nanoTime() + "@test.local");
            acc.setFullName("Test Owner");
            acc.setPasswordHash("hashed");
            acc.setStatus(AccountStatus.ACTIVE);
            acc.setEmailVerifiedAt(Instant.now());
            acc = accounts.save(acc);
            ownerId = acc.getAccountId();

            var h = new House();
            h.setHouseName("Evidence House");
            h.setAddress("123 Test St");
            h.setStatus("ACTIVE");
            h.setOwnerAccount(acc);
            h = houses.save(h);
            houseId = h.getHouseId();

            var hm = new HouseMember();
            hm.setHouse(h);
            hm.setAccount(acc);
            hm.setDisplayName("Test Owner");
            hm.setRole(MemberRole.OWNER);
            hm.setStatus(MemberStatus.ACTIVE);
            hm.setJoinedAt(LocalDateTime.now());
            members.save(hm);

            var r = new Robot();
            r.setRobotName("PatrolBot");
            r.setSerialNumber("SN-" + System.nanoTime());
            r.setHouse(h);
            r.setStatus("ONLINE");
            robot = robots.save(r);
            return null;
        });
    }

    private Media createMedia(String name) {
        Media m = new Media();
        m.setMediaType("IMAGE");
        m.setFileName(name);
        m.setMimeType("image/jpeg");
        m.setFileSize(20480L);
        m.setObjectKey("test/" + name);
        m.setFilePath("test/" + name);
        m.setUploadStatus("AVAILABLE");
        m.setMediaSource("ROBOT_EVENT");
        m.setRetentionClass("UNKNOWN");
        m.setCreatedAt(LocalDateTime.now());
        return mediaRepo.save(m);
    }

    @Test
    void alertLinksEvidenceAndExposesInResponse() {
        Media m1 = createMedia("evidence1.jpg");
        Media m2 = createMedia("evidence2.jpg");

        var dispatch = distributionService.distributeRobotAlert(
                ownerId, robot, "UNKNOWN_PERSON", "HIGH",
                "Phát hiện người lạ", "Robot thấy người lạ tại phòng khách",
                "ROBOT", "idemp-" + System.nanoTime(),
                List.of(m1.getMediaId(), m2.getMediaId())
        );

        Long alertId = dispatch.alertId();
        assertThat(alertId).isNotNull();

        // Verify alert_evidence table rows
        List<AlertEvidence> links = evidenceRepo.findByAlertAlertIdOrderBySortOrderAsc(alertId);
        assertThat(links).hasSize(2);
        assertThat(links.get(0).getMedia().getMediaId()).isEqualTo(m1.getMediaId());
        assertThat(links.get(0).getSortOrder()).isEqualTo(0);
        assertThat(links.get(1).getMedia().getMediaId()).isEqualTo(m2.getMediaId());
        assertThat(links.get(1).getSortOrder()).isEqualTo(1);

        // Verify AlertService.get returns evidence
        AlertResponse resp = alertService.get(ownerId, alertId);
        assertThat(resp.evidence()).hasSize(2);
        assertThat(resp.evidence().get(0).mediaId()).isEqualTo(m1.getMediaId());
        assertThat(resp.evidence().get(0).thumbnailUrl()).isEqualTo("/api/media/" + m1.getMediaId() + "/thumbnail");
        assertThat(resp.evidence().get(0).contentUrl()).isEqualTo("/api/media/" + m1.getMediaId() + "/content");
        assertThat(resp.evidence().get(0).evidenceRole()).isEqualTo("PRIMARY");

        // Verify AlertService.list returns evidence
        var page = alertService.list(ownerId, houseId, null, null, null, null, null, null, PageRequest.of(0, 10));
        assertThat(page.getContent()).isNotEmpty();
        AlertResponse fromList = page.getContent().stream().filter(a -> a.id().equals(alertId)).findFirst().orElseThrow();
        assertThat(fromList.evidence()).hasSize(2);
    }

    @Test
    void alertWithoutEvidenceReturnsEmptyList() {
        var dispatch = distributionService.distributeRobotAlert(
                ownerId, robot, "GAS_LEAK", "CRITICAL",
                "Rò rỉ khí gas", "Cảm biến gas vượt ngưỡng",
                "SENSOR", "idemp-" + System.nanoTime(),
                List.of()
        );

        Long alertId = dispatch.alertId();
        AlertResponse resp = alertService.get(ownerId, alertId);
        assertThat(resp.evidence()).isEmpty();
    }

    @Test
    void listLoadsSeverityHistoryForAllAlertsInThePage() {
        var first = distributionService.distributeRobotAlert(ownerId, robot, "FIRE", "HIGH",
                "Alert history 1", "Message", "ROBOT", "history-1-" + System.nanoTime(), List.of());
        var second = distributionService.distributeRobotAlert(ownerId, robot, "SMOKE", "WARNING",
                "Alert history 2", "Message", "ROBOT", "history-2-" + System.nanoTime(), List.of());
        for (Long alertId : List.of(first.alertId(), second.alertId())) {
            var history = new AlertSeverityHistory();
            history.setAlert(alerts.findById(alertId).orElseThrow());
            history.setPreviousSeverity("INFO");
            history.setNewSeverity("HIGH");
            history.setReason("Integration test");
            history.setChangedAt(Instant.now());
            severityHistoryRepo.save(history);
        }

        var page = alertService.list(ownerId, houseId, null, null, null, null, null, null, PageRequest.of(0, 10));

        assertThat(page.getContent()).filteredOn(alert -> alert.id().equals(first.alertId())).singleElement()
                .satisfies(alert -> assertThat(alert.severityHistory()).hasSize(1));
        assertThat(page.getContent()).filteredOn(alert -> alert.id().equals(second.alertId())).singleElement()
                .satisfies(alert -> assertThat(alert.severityHistory()).hasSize(1));
    }

    @Test
    void twoAlertsReferencingSameMediaCanUnlinkIndependently() throws Exception {
        Media shared = createMedia("shared.jpg");

        var d1 = distributionService.distributeRobotAlert(
                ownerId, robot, "UNKNOWN_PERSON", "HIGH",
                "Alert 1", "Message 1", "ROBOT", "idemp1-" + System.nanoTime(),
                List.of(shared.getMediaId())
        );
        var d2 = distributionService.distributeRobotAlert(
                ownerId, robot, "INTRUSION", "HIGH",
                "Alert 2", "Message 2", "ROBOT", "idemp2-" + System.nanoTime(),
                List.of(shared.getMediaId())
        );

        Long alert1 = d1.alertId();
        Long alert2 = d2.alertId();

        assertThat(evidenceRepo.countByMediaMediaId(shared.getMediaId())).isEqualTo(2);

        // Call unlink via API: DELETE /api/alerts/{id}/evidence/{mediaId}
        mvc.perform(delete("/api/alerts/" + alert1 + "/evidence/" + shared.getMediaId())
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()))))
                .andExpect(status().isNoContent());

        // Verify Alert 1 no longer has the evidence
        AlertResponse resp1 = alertService.get(ownerId, alert1);
        assertThat(resp1.evidence()).isEmpty();

        // Verify Alert 2 still has the evidence
        AlertResponse resp2 = alertService.get(ownerId, alert2);
        assertThat(resp2.evidence()).hasSize(1);
        assertThat(resp2.evidence().get(0).mediaId()).isEqualTo(shared.getMediaId());

        // Verify the media record itself still exists
        assertThat(mediaRepo.findById(shared.getMediaId())).isPresent();
    }
}
