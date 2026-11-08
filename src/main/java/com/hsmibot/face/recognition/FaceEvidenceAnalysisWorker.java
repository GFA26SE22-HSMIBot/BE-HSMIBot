package com.hsmibot.face.recognition;

import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionStepRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.util.*;

/**
 * Backend face recognition of Robot evidence. A PERSON_DETECTION step with uploaded evidence stays RUNNING after the
 * Robot result commits; this worker (its own single thread, never the MQTT consumer or outbox) analyzes the images
 * one job at a time, then completes the step so CHECK_IF/LOG_EVENT/PUSH_ALERT run on the final identity. Every failure
 * becomes UNVERIFIED with a reason, so a job is never retried in a loop and never turned into UNKNOWN.
 */
@Component
public class FaceEvidenceAnalysisWorker {
    private static final Logger log = LoggerFactory.getLogger(FaceEvidenceAnalysisWorker.class);
    private final MissionStepRepository steps;
    private final MediaRepository media;
    private final MediaStorage storage;
    private final FaceAiClient ai;
    private final FaceGallery gallery;
    private final MissionExecutionService execution;
    private final JsonMapper json;
    private final com.hsmibot.media.service.MediaRetentionPolicy retention;
    private final com.hsmibot.media.service.MediaOperationLock operationLock;
    private final com.hsmibot.workflow.mqtt.MqttMediaCoordinator coordinator;
    private final FaceRecognizer.Thresholds thresholds;
    private final boolean enabled;
    private final TransactionTemplate read, write;

    public FaceEvidenceAnalysisWorker(MissionStepRepository steps, MediaRepository media, MediaStorage storage,
            FaceAiClient ai, FaceGallery gallery, MissionExecutionService execution, JsonMapper json, PlatformTransactionManager manager,
            com.hsmibot.media.service.MediaRetentionPolicy retention, com.hsmibot.media.service.MediaOperationLock operationLock,
            com.hsmibot.workflow.mqtt.MqttMediaCoordinator coordinator,
            @Value("${app.face.analysis.enabled:true}") boolean enabled,
            @Value("${app.face.recognition.known-min-similarity:0.45}") double known,
            @Value("${app.face.recognition.known-min-margin:0.08}") double margin,
            @Value("${app.face.recognition.unknown-max-similarity:0.25}") double unknown) {
        this.steps = steps; this.media = media; this.storage = storage; this.ai = ai; this.gallery = gallery;
        this.execution = execution; this.json = json; this.enabled = enabled; this.retention = retention; this.operationLock = operationLock;
        this.coordinator = coordinator;
        this.thresholds = new FaceRecognizer.Thresholds(known, margin, unknown);
        read = new TransactionTemplate(manager); read.setReadOnly(true);
        write = new TransactionTemplate(manager);
    }

    @Configuration(proxyBeanMethods = false)
    static class Scheduling {
        // AI calls take seconds; keep them off Boot's shared scheduler that drives the MQTT outbox.
        @Bean(name = "faceAnalysisScheduler", defaultCandidate = false)
        ThreadPoolTaskScheduler faceAnalysisScheduler() {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setPoolSize(1); scheduler.setThreadNamePrefix("face-analysis-");
            return scheduler;
        }
    }

    @Scheduled(fixedDelayString = "${app.face.analysis.poll-ms:2000}", scheduler = "faceAnalysisScheduler")
    public void poll() {
        if (enabled) processPending();
    }

    /** Analyzes up to five waiting steps; returns how many were completed. */
    public int processPending() {
        int done = 0;
        for (var id : Objects.requireNonNull(read.execute(s -> steps.awaitingAnalysis(PageRequest.of(0, 5))))) {
            try {
                if (analyze(id)) done++;
            } catch (RuntimeException e) {
                log.warn("Face evidence analysis of step {} deferred ({})", id, e.getClass().getSimpleName());
            }
        }
        return done;
    }

    private record Evidence(long mediaId, String objectKey) {}
    private record Job(Long missionId, Long houseId, String output, List<Evidence> evidence, Map<Long, String> rejected) {}

    public boolean analyze(Long missionStepId) {
        var job = read.execute(s -> load(missionStepId));
        if (job == null) return false;
        var inputs = new ArrayList<FaceRecognizer.ImageInput>();
        String fingerprint = null;
        job.rejected().forEach((id, code) -> inputs.add(new FaceRecognizer.ImageInput(id, null, code)));
        for (var e : job.evidence()) {
            try {
                byte[] bytes;
                try (var stream = storage.open(e.objectKey())) { bytes = stream.readNBytes(25 * 1024 * 1024 + 1); }
                if (bytes.length > 25 * 1024 * 1024) throw new IllegalStateException("Evidence exceeds analysis limit");
                var analysis = ai.analyze(bytes, "image/jpeg");
                inputs.add(new FaceRecognizer.ImageInput(e.mediaId(), analysis, null));
                fingerprint = analysis.fingerprint();
            } catch (FaceAiClient.UnavailableException u) {
                inputs.add(new FaceRecognizer.ImageInput(e.mediaId(), null, u.getMessage()));
            } catch (java.io.IOException storageFailure) {
                inputs.add(new FaceRecognizer.ImageInput(e.mediaId(), null, "EVIDENCE_UNREADABLE"));
            } catch (RuntimeException storageFailure) {
                inputs.add(new FaceRecognizer.ImageInput(e.mediaId(), null, "EVIDENCE_UNREADABLE"));
            }
        }
        inputs.sort(Comparator.comparingLong(FaceRecognizer.ImageInput::mediaId));
        var people = fingerprint == null ? List.<FaceRecognizer.Person>of() : gallery.load(job.houseId(), fingerprint);
        var result = FaceRecognizer.recognize(inputs, people, thresholds);
        var output = merge(job.output(), result, fingerprint);
        log.info("Face evidence step {}: {} ({})", missionStepId, result.status(), result.reason());
        // The recognition outcome also sets how long this evidence is kept (KNOWN 3 d, UNKNOWN 14 d, UNVERIFIED 7 d).
        var evidence = inputs.stream().map(FaceRecognizer.ImageInput::mediaId).toList();
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Media mutexes must be acquired before starting classification transaction");
        return coordinator.forMissionWithMedia(job.missionId(), evidence, () -> {
            if (!Objects.equals(job, load(missionStepId))) return false;
            coordinator.requireNoUnresolvedOperations(job.missionId(), evidence);
            if (!execution.completeAnalysis(missionStepId, output)) return false;
            retention.classify(job.evidence().stream().map(Evidence::mediaId).toList(), result.status());
            return true;
        });
    }

    /** Only AVAILABLE images reserved for this very step are analyzed; nothing the Robot names is trusted further. */
    private Job load(Long missionStepId) {
        var s = steps.findById(missionStepId).orElse(null);
        if (s == null || !"RUNNING".equals(s.getStatus()) || s.getOutputData() == null) return null;
        var mission = s.getMissionTask().getMission();
        var output = json.readTree(s.getOutputData());
        var evidence = new ArrayList<Evidence>(); var rejected = new LinkedHashMap<Long, String>();
        for (var item : output.path("evidence").path("media")) {
            long id = item.path("media_id").asLong();
            var m = media.findById(id).orElse(null);
            if (m != null && "AVAILABLE".equals(m.getUploadStatus()) && m.getObjectKey() != null && "image/jpeg".equals(m.getMimeType())
                    && m.getMissionEvent() != null && m.getMissionEvent().getMissionStep() != null
                    && m.getMissionEvent().getMission() != null && mission.getMissionId().equals(m.getMissionEvent().getMission().getMissionId())
                    && missionStepId.equals(m.getMissionEvent().getMissionStep().getMissionStepId()))
                evidence.add(new Evidence(id, m.getObjectKey()));
            else rejected.put(id, "EVIDENCE_UNREADABLE");
        }
        return new Job(mission.getMissionId(), mission.getRobot().getHouse().getHouseId(), s.getOutputData(), evidence, rejected);
    }

    private String merge(String robotOutput, FaceRecognizer.Result r, String fingerprint) {
        var out = (ObjectNode) json.readTree(robotOutput);
        out.put("recognition_status", r.status());
        if (r.person() == null) out.putNull("person_id"); else out.put("person_id", String.valueOf(r.person().profileId()));
        out.put("unknown_person", "UNKNOWN".equals(r.status()));
        var rec = out.putObject("recognition").put("status", r.status()).put("reason", r.reason());
        if (r.person() == null) rec.putNull("person_id").putNull("house_member_id").putNull("display_name");
        else rec.put("person_id", String.valueOf(r.person().profileId())).put("house_member_id", r.person().memberId())
                .put("display_name", r.person().name());
        if (r.similarity() == null) rec.putNull("similarity"); else rec.put("similarity", r.similarity());
        if (r.margin() == null) rec.putNull("margin"); else rec.put("margin", r.margin());
        var images = rec.putArray("images");
        for (var i : r.images()) {
            var node = images.addObject().put("media_id", i.mediaId()).put("faces", i.faces()).put("usable_faces", i.usableFaces());
            if (i.error() == null) node.putNull("error"); else node.put("error", i.error());
            var votes = node.putArray("votes");
            for (var v : i.votes()) {
                var vote = votes.addObject().put("decision", v.decision()).put("similarity", v.similarity());
                if (v.profileId() == null) vote.putNull("person_id"); else vote.put("person_id", String.valueOf(v.profileId()));
            }
        }
        if (fingerprint == null) rec.putNull("model"); else rec.put("model", fingerprint);
        rec.putObject("thresholds").put("known_min_similarity", thresholds.knownMinSimilarity())
                .put("known_min_margin", thresholds.knownMinMargin()).put("unknown_max_similarity", thresholds.unknownMaxSimilarity());
        rec.put("calibrated", false).put("liveness_verified", false);
        return out.toString();
    }
}
