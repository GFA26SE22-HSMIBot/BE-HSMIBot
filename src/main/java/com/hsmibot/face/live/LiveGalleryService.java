package com.hsmibot.face.live;

import com.hsmibot.face.live.entity.FaceVisitor;
import com.hsmibot.face.live.entity.FaceVisitorEmbedding;
import com.hsmibot.face.live.repository.FaceVisitorEmbeddingRepository;
import com.hsmibot.face.live.repository.FaceVisitorRepository;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.recognition.FaceGallery;
import com.hsmibot.face.repository.FaceEmbeddingRepository;
import com.hsmibot.face.repository.FaceImageRepository;
import com.hsmibot.face.service.PrivateFaceStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/**
 * Combined MEMBER + VISITOR gallery for the live AI worker. Member vectors reuse {@link FaceGallery};
 * visitor vectors are embedded lazily per model fingerprint.
 */
@Service
public class LiveGalleryService {
    private static final Logger log = LoggerFactory.getLogger(LiveGalleryService.class);
    private final FaceGallery members;
    private final FaceImageRepository memberImages;
    private final FaceEmbeddingRepository memberEmbeddings;
    private final FaceVisitorRepository visitors;
    private final FaceVisitorEmbeddingRepository visitorEmbeddings;
    private final PrivateFaceStorage storage;
    private final FaceAiClient ai;
    private final TransactionTemplate read, write;

    public LiveGalleryService(FaceGallery members, FaceImageRepository memberImages,
            FaceEmbeddingRepository memberEmbeddings, FaceVisitorRepository visitors,
            FaceVisitorEmbeddingRepository visitorEmbeddings, PrivateFaceStorage storage,
            FaceAiClient ai, PlatformTransactionManager manager) {
        this.members = members;
        this.memberImages = memberImages;
        this.memberEmbeddings = memberEmbeddings;
        this.visitors = visitors;
        this.visitorEmbeddings = visitorEmbeddings;
        this.storage = storage;
        this.ai = ai;
        read = new TransactionTemplate(manager);
        read.setReadOnly(true);
        // Same as FaceGallery: visitor lazy-embed must not join the read-only gallery TX.
        write = new TransactionTemplate(manager);
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record Snapshot(
            String version,
            String modelFingerprint,
            List<LiveGalleryEntry> entries,
            String readiness,
            int memberImagesExpected,
            int memberEmbeddingsReady,
            int visitorsExpected,
            int visitorEmbeddingsReady) {
        public Snapshot(String version, String modelFingerprint, List<LiveGalleryEntry> entries) {
            this(version, modelFingerprint, entries, "READY", 0, 0, 0, 0);
        }
    }

    public Snapshot snapshot(Long houseId) {
        if (!ai.configured()) return new Snapshot("empty", "", List.of(), "UNAVAILABLE", 0, 0, 0, 0);
        String fingerprint = resolveFingerprint(houseId);
        if (fingerprint == null || fingerprint.isBlank()) {
            return new Snapshot("empty", "", List.of(), "UNAVAILABLE", 0, 0, 0, 0);
        }

        var registered = Objects.requireNonNull(read.execute(s -> memberImages.galleryImages(houseId)));
        int memberExpected = registered.size();
        var entries = new ArrayList<LiveGalleryEntry>();
        // Lazy re-embed for current fingerprint; prior fingerprint rows are left intact for rollback.
        for (var person : members.load(houseId, fingerprint)) {
            entries.add(new LiveGalleryEntry("MEMBER", person.memberId(), person.name(), person.vector()));
        }
        int memberReady = (int) entries.stream().filter(e -> "MEMBER".equals(e.subjectKind())).count();
        var memberIds = registered.stream().map(i -> i.getImageId()).toList();
        int memberAttempted = memberExpected == 0 ? 0 : Objects.requireNonNull(read.execute(s ->
                memberEmbeddings.findByFaceImageIdInAndModelFingerprint(memberIds, fingerprint))).size();

        var active = Objects.requireNonNull(read.execute(s -> visitors.activeForHouse(houseId)));
        int visitorExpected = active.size();
        int visitorReady = 0;
        int visitorAttempted = 0;
        if (!active.isEmpty()) {
            var stored = new HashMap<Long, List<FaceVisitorEmbedding>>();
            read.executeWithoutResult(s -> visitorEmbeddings
                    .findByFaceVisitorIdInAndModelFingerprint(
                            active.stream().map(FaceVisitor::getFaceVisitorId).toList(), fingerprint)
                    .forEach(e -> stored.computeIfAbsent(e.getFaceVisitorId(), ignored -> new ArrayList<>()).add(e)));
            for (var v : active) {
                var personEmbeddings = stored.getOrDefault(v.getFaceVisitorId(), List.of());
                personEmbeddings = personEmbeddings.stream()
                        .sorted(Comparator.comparingInt(FaceVisitorEmbedding::getSourceSlot)).toList();
                if (personEmbeddings.isEmpty()) {
                    var legacy = embedVisitor(v.getFaceVisitorId(), v.getStorageKey(), v.getContentType(), fingerprint);
                    personEmbeddings = legacy == null ? List.of() : List.of(legacy);
                }
                if (!personEmbeddings.isEmpty()) visitorAttempted++;
                for (var emb : personEmbeddings) {
                    if ("READY".equals(emb.getStatus()) && emb.getVector() != null) {
                        visitorReady++;
                        entries.add(new LiveGalleryEntry("VISITOR", v.getFaceVisitorId(), v.getDisplayName(),
                                FaceAiClient.decode(emb.getVector()), null));
                        break;
                    }
                }
            }
        }
        // REBUILDING only while some enrollment still lacks a fingerprint row (retry next refresh).
        boolean membersDone = memberExpected == 0 || memberAttempted >= memberExpected;
        boolean visitorsDone = visitorExpected == 0 || visitorAttempted >= visitorExpected;
        String readiness = (membersDone && visitorsDone) ? "READY" : "REBUILDING";
        return new Snapshot(versionOf(entries, fingerprint), fingerprint, List.copyOf(entries),
                readiness, memberExpected, memberReady, visitorExpected, visitorReady);
    }

    private String resolveFingerprint(Long houseId) {
        // Ask the live service which model it runs, never a stored "latest" fingerprint, so
        // vectors from another model rollout are never served. A per-refresh image probe
        // would cost one full inference every gallery refresh.
        try {
            return ai.modelFingerprint();
        } catch (RuntimeException e) {
            log.warn("Live gallery fingerprint unavailable for house {} ({})", houseId, e.getMessage());
            return "";
        }
    }

    private FaceVisitorEmbedding embedVisitor(Long visitorId, String storageKey, String contentType, String fingerprint) {
        FaceAiClient.Analysis analysis;
        try {
            analysis = ai.analyze(storage.read(storageKey), contentType);
        } catch (RuntimeException e) {
            log.warn("Visitor {} not embedded ({})", visitorId, e.getClass().getSimpleName());
            return null;
        }
        if (!fingerprint.equals(analysis.fingerprint())) return null;
        var usable = analysis.faces().stream().filter(FaceAiClient.Face::usable).toList();
        var e = new FaceVisitorEmbedding();
        e.setFaceVisitorId(visitorId);
        e.setSourceSlot(1);
        e.setModelFingerprint(fingerprint);
        e.setCreatedAt(Instant.now());
        if (usable.size() == 1) {
            e.setStatus("READY");
            e.setVector(FaceAiClient.encode(usable.getFirst().embedding()));
        } else {
            e.setStatus(usable.isEmpty()
                    ? (analysis.faces().isEmpty() ? "NO_FACE" : "LOW_QUALITY")
                    : "MULTIPLE_FACES");
        }
        try {
            return write.execute(s -> visitorEmbeddings.saveAndFlush(e));
        } catch (DataIntegrityViolationException raced) {
            return read.execute(s -> visitorEmbeddings
                    .findByFaceVisitorIdInAndModelFingerprint(List.of(visitorId), fingerprint)
                    .stream().findFirst().orElse(null));
        }
    }

    static String versionOf(List<LiveGalleryEntry> entries, String fingerprint) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(fingerprint.getBytes(StandardCharsets.UTF_8));
            for (var e : entries) {
                digest.update(e.subjectKind().getBytes(StandardCharsets.UTF_8));
                digest.update(Long.toString(e.subjectId()).getBytes(StandardCharsets.UTF_8));
                digest.update(e.displayName().getBytes(StandardCharsets.UTF_8));
                digest.update((e.validUntil() == null ? "" : e.validUntil().toString()).getBytes(StandardCharsets.UTF_8));
                var buf = ByteBuffer.allocate(e.vector().length * 4);
                for (float f : e.vector()) buf.putFloat(f);
                digest.update(buf.array());
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 32);
        } catch (Exception e) {
            return UUID.randomUUID().toString().replace("-", "");
        }
    }
}
