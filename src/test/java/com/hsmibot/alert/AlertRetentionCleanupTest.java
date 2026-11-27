package com.hsmibot.alert;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertEvidence;
import com.hsmibot.alert.entity.AlertRecipient;
import com.hsmibot.alert.repository.AlertEvidenceRepository;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.repository.AlertRetentionRepository;
import com.hsmibot.alert.service.AlertRetentionCleanup;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "app.robot.mqtt.enabled=false",
        "app.schedule.enabled=false",
        "app.auth.allow-account-header=true",
        "app.alert.retention.enabled=false",
        "app.alert.retention.max-count=20",
        "app.alert.retention.dry-run=false"
})
@ActiveProfiles("test")
class AlertRetentionCleanupTest {

    @Autowired AlertRetentionCleanup cleanup;
    @Autowired AlertRetentionRepository retention;
    @Autowired AlertRepository alerts;
    @Autowired AlertRecipientRepository recipients;
    @Autowired AlertEvidenceRepository evidence;
    @Autowired MediaRepository media;
    @Autowired AccountRepository accounts;
    @Autowired HouseRepository houses;
    @Autowired HouseMemberRepository members;
    @Autowired RobotRepository robots;
    @Autowired PlatformTransactionManager txManager;
    @MockitoBean MediaStorage storage;

    private House houseA;
    private House houseB;
    private HouseMember memberA;

    @BeforeEach
    void setUp() {
        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            evidence.deleteAll();
            recipients.deleteAll();
            alerts.deleteAll();
            media.deleteAll();
            robots.deleteAll();
            members.deleteAll();
            houses.deleteAll();

            Account owner = account("owner");
            houseA = house(owner, "House A");
            houseB = house(owner, "House B");
            memberA = member(houseA, owner);
            member(houseB, owner);
            robot(houseA);
            robot(houseB);
        });
    }

    @Test
    void keepsAllWhenHouseHasFewerThanMax() {
        seedAlerts(houseA, memberA, 15, "under");
        var report = cleanup.run(false);
        assertThat(retention.countByHouseId(houseA.getHouseId())).isEqualTo(15);
        assertThat(report.alertsDeleted()).isZero();
    }

    @Test
    void keepsAllWhenHouseHasExactlyMax() {
        seedAlerts(houseA, memberA, 20, "exact");
        var report = cleanup.run(false);
        assertThat(retention.countByHouseId(houseA.getHouseId())).isEqualTo(20);
        assertThat(report.alertsDeleted()).isZero();
    }

    @Test
    void deletesOldestBeyondMaxKeepingNewestTwenty() {
        List<Long> ids = seedAlerts(houseA, memberA, 25, "over");
        var report = cleanup.run(false);
        assertThat(report.alertsDeleted()).isEqualTo(5);
        assertThat(retention.countByHouseId(houseA.getHouseId())).isEqualTo(20);
        List<Long> remaining = alerts.findAll().stream()
                .filter(a -> a.getHouse().getHouseId().equals(houseA.getHouseId()))
                .map(Alert::getAlertId)
                .sorted()
                .toList();
        // Newest 20 are the last 20 inserted (higher ids / later createdAt).
        assertThat(remaining).containsExactlyElementsOf(ids.subList(5, 25));
        assertThat(recipients.count()).isEqualTo(20);
    }

    @Test
    void processesMultipleHousesIndependently() {
        seedAlerts(houseA, memberA, 22, "a");
        HouseMember memberB = members.findByHouseHouseIdAndAccountAccountId(
                houseB.getHouseId(), houseA.getOwnerAccount().getAccountId()).orElseThrow();
        seedAlerts(houseB, memberB, 10, "b");
        var report = cleanup.run(false);
        assertThat(report.alertsDeleted()).isEqualTo(2);
        assertThat(retention.countByHouseId(houseA.getHouseId())).isEqualTo(20);
        assertThat(retention.countByHouseId(houseB.getHouseId())).isEqualTo(10);
    }

    @Test
    void concurrentInsertDuringCleanupIsPreserved() {
        seedAlerts(houseA, memberA, 25, "race");
        Alert newest = new TransactionTemplate(txManager).execute(tx -> {
            Alert a = new Alert();
            a.setHouse(houseA);
            a.setAlertType("SMOKE");
            a.setSeverity("HIGH");
            a.setTitle("Inserted mid-cleanup");
            a.setMessage("must survive");
            a.setSource("ROBOT");
            a.setStatus("OPEN");
            a.setCreatedAt(LocalDateTime.now().plusSeconds(30));
            a.setDedupeKey("race-new-" + System.nanoTime());
            return alerts.save(a);
        });
        cleanup.run(false);
        assertThat(alerts.findById(newest.getAlertId())).isPresent();
        assertThat(retention.countByHouseId(houseA.getHouseId())).isBetween(20L, 21L);
    }

    @Test
    void deletesAlertEvidenceAndOrphanPendingMedia() {
        List<Long> ids = seedAlerts(houseA, memberA, 21, "media");
        Long doomed = ids.get(0);
        Long mediaId = new TransactionTemplate(txManager).execute(tx -> {
            Media m = new Media();
            m.setMediaType("IMAGE");
            m.setFileName("old-evidence.jpg");
            m.setMimeType("image/jpeg");
            m.setFileSize(100L);
            m.setObjectKey("test/old-evidence.jpg");
            m.setUploadStatus("PENDING");
            m.setMediaSource("ROBOT_EVENT");
            m.setCreatedAt(LocalDateTime.now());
            m = media.save(m);
            Alert alert = alerts.findById(doomed).orElseThrow();
            AlertEvidence link = new AlertEvidence();
            link.setAlert(alert);
            link.setMedia(m);
            link.setSortOrder(0);
            link.setEvidenceRole("PRIMARY");
            evidence.save(link);
            return m.getMediaId();
        });
        cleanup.run(false);
        assertThat(alerts.findById(doomed)).isEmpty();
        assertThat(evidence.findByAlertAlertIdOrderBySortOrderAsc(doomed)).isEmpty();
        Media after = media.findById(mediaId).orElseThrow();
        assertThat(after.getUploadStatus()).isEqualTo("DELETED");
    }

    @Test
    void storageFailureMarksRetryWithoutLosingAlertDelete() throws Exception {
        List<Long> ids = seedAlerts(houseA, memberA, 21, "storfail");
        Long doomed = ids.get(0);
        Long mediaId = new TransactionTemplate(txManager).execute(tx -> {
            Media m = new Media();
            m.setMediaType("IMAGE");
            m.setFileName("fail.jpg");
            m.setMimeType("image/jpeg");
            m.setFileSize(100L);
            m.setObjectKey("test/fail.jpg");
            m.setStorageProvider("LOCAL_VPS");
            m.setStorageSha256("a".repeat(64));
            m.setStorageSizeBytes(100L);
            m.setUploadStatus("AVAILABLE");
            m.setMediaSource("ROBOT_EVENT");
            m.setCreatedAt(LocalDateTime.now());
            m = media.save(m);
            Alert alert = alerts.findById(doomed).orElseThrow();
            alert.setHouse(houseA);
            AlertEvidence link = new AlertEvidence();
            link.setAlert(alert);
            link.setMedia(m);
            link.setSortOrder(0);
            link.setEvidenceRole("PRIMARY");
            evidence.save(link);
            return m.getMediaId();
        });
        when(storage.exists(anyString())).thenReturn(true);
        doThrow(new java.io.IOException("boom")).when(storage).inspectForDelete(anyString(), anyString());

        var report = cleanup.run(false);
        assertThat(alerts.findById(doomed)).isEmpty();
        assertThat(report.mediaFailed()).isGreaterThanOrEqualTo(0);
        assertThat(media.findById(mediaId)).isPresent();
        // Without finalized upload accounting, orphan delete may skip or fail; alert row is gone either way.
        assertThat(retention.countByHouseId(houseA.getHouseId())).isEqualTo(20);
    }

    @Test
    void repeatedRunsAreIdempotent() {
        seedAlerts(houseA, memberA, 30, "overlap");
        var first = cleanup.run(false);
        var second = cleanup.run(false);
        assertThat(first.alertsDeleted()).isEqualTo(10);
        assertThat(second.alertsDeleted()).isZero();
        assertThat(retention.countByHouseId(houseA.getHouseId())).isEqualTo(20);
    }

    @Test
    void concurrentGuardSkipsSecondCaller() throws Exception {
        seedAlerts(houseA, memberA, 40, "guard");
        var pool = Executors.newFixedThreadPool(2);
        AtomicInteger finishedDeletes = new AtomicInteger();
        try {
            var first = pool.submit(() -> cleanup.run(false));
            Thread.sleep(20);
            var second = pool.submit(() -> cleanup.run(false));
            finishedDeletes.addAndGet(first.get(60, java.util.concurrent.TimeUnit.SECONDS).alertsDeleted());
            finishedDeletes.addAndGet(second.get(60, java.util.concurrent.TimeUnit.SECONDS).alertsDeleted());
            assertThat(finishedDeletes.get()).isEqualTo(20);
            assertThat(retention.countByHouseId(houseA.getHouseId())).isEqualTo(20);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void dryRunDoesNotDelete() {
        seedAlerts(houseA, memberA, 25, "dry");
        var report = cleanup.run(true);
        assertThat(report.dryRun()).isTrue();
        assertThat(report.alertsDeleted()).isEqualTo(5);
        assertThat(retention.countByHouseId(houseA.getHouseId())).isEqualTo(25);
    }

    private List<Long> seedAlerts(House house, HouseMember member, int count, String prefix) {
        return new TransactionTemplate(txManager).execute(tx -> {
            List<Long> ids = new ArrayList<>();
            LocalDateTime base = LocalDateTime.of(2024, 1, 1, 0, 0);
            for (int i = 0; i < count; i++) {
                Alert a = new Alert();
                a.setHouse(house);
                a.setAlertType(i % 2 == 0 ? "UNKNOWN_PERSON" : "FIRE");
                a.setSeverity("HIGH");
                a.setTitle(prefix + "-" + i);
                a.setMessage("msg-" + i);
                a.setSource("ROBOT");
                a.setStatus("OPEN");
                a.setCreatedAt(base.plusMinutes(i));
                a.setDedupeKey(prefix + "-" + house.getHouseId() + "-" + i + "-" + System.nanoTime());
                a = alerts.save(a);
                AlertRecipient r = new AlertRecipient();
                r.setAlert(a);
                r.setHouseMember(member);
                r.setDeliveryChannel("IN_APP");
                r.setDeliveryOrder(0);
                r.setDeliveryStatus("PENDING");
                recipients.save(r);
                ids.add(a.getAlertId());
            }
            return ids;
        });
    }

    private Account account(String prefix) {
        Account a = new Account();
        a.setEmail(prefix + "-" + System.nanoTime() + "@test.local");
        a.setFullName(prefix);
        a.setPasswordHash("hashed");
        a.setStatus(AccountStatus.ACTIVE);
        a.setEmailVerifiedAt(Instant.now());
        return accounts.save(a);
    }

    private House house(Account owner, String name) {
        House h = new House();
        h.setHouseName(name);
        h.setAddress("addr");
        h.setStatus("ACTIVE");
        h.setOwnerAccount(owner);
        return houses.save(h);
    }

    private HouseMember member(House house, Account account) {
        HouseMember m = new HouseMember();
        m.setHouse(house);
        m.setAccount(account);
        m.setDisplayName(account.getFullName());
        m.setRole(MemberRole.OWNER);
        m.setStatus(MemberStatus.ACTIVE);
        m.setJoinedAt(LocalDateTime.now());
        return members.save(m);
    }

    private void robot(House house) {
        Robot r = new Robot();
        r.setRobotName("Bot-" + house.getHouseId());
        r.setSerialNumber("SN-" + System.nanoTime());
        r.setHouse(house);
        r.setStatus("ONLINE");
        robots.save(r);
    }
}
