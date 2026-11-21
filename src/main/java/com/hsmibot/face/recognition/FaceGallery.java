package com.hsmibot.face.recognition;

import com.hsmibot.face.entity.FaceEmbedding;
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
import java.time.*;
import java.util.*;

/**
 * The recognition gallery is derived from registered House face images (the source of truth). An image without an
 * embedding for the current model fingerprint is embedded on first use and stored; a model change therefore rebuilds
 * the gallery lazily, and embeddings of another model are never compared. Registered images are never modified.
 */
@Service
public class FaceGallery {
    private static final Logger log = LoggerFactory.getLogger(FaceGallery.class);
    private final FaceImageRepository images;
    private final FaceEmbeddingRepository embeddings;
    private final PrivateFaceStorage storage;
    private final FaceAiClient ai;
    private final Clock clock;
    private final TransactionTemplate read, write;

    public FaceGallery(FaceImageRepository images, FaceEmbeddingRepository embeddings, PrivateFaceStorage storage,
                       FaceAiClient ai, Clock clock, PlatformTransactionManager manager) {
        this.images = images; this.embeddings = embeddings; this.storage = storage; this.ai = ai; this.clock = clock;
        read = new TransactionTemplate(manager); read.setReadOnly(true);
        // Lazy re-embed after a model fingerprint change is often called from a read-only
        // gateway transaction (workerGallery). REQUIRES_NEW lets the INSERT commit.
        write = new TransactionTemplate(manager);
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    private record Registered(Long imageId, Long profileId, Long memberId, String name, String storageKey, String contentType) {}

    public List<FaceRecognizer.Person> load(Long houseId, String fingerprint) {
        var registered = read.execute(s -> images.galleryImages(houseId).stream().map(i -> new Registered(i.getImageId(),
                i.getProfile().getFaceProfileId(), i.getProfile().getHouseMember().getHouseMemberId(),
                i.getProfile().getHouseMember().getDisplayName(), i.getStorageKey(), i.getContentType())).toList());
        if (registered.isEmpty()) return List.of();
        var stored = new HashMap<Long, FaceEmbedding>();
        read.executeWithoutResult(s -> embeddings.findByFaceImageIdInAndModelFingerprint(
                registered.stream().map(Registered::imageId).toList(), fingerprint).forEach(e -> stored.put(e.getFaceImageId(), e)));
        var people = new ArrayList<FaceRecognizer.Person>();
        for (var r : registered) {
            var e = stored.containsKey(r.imageId()) ? stored.get(r.imageId()) : embed(r, fingerprint);
            if (e != null && "READY".equals(e.getStatus()))
                people.add(new FaceRecognizer.Person(r.profileId(), r.memberId(), r.name(), FaceAiClient.decode(e.getVector())));
        }
        return people;
    }

    /** Embeds one registered image; a transient failure stores nothing so the next analysis retries it. */
    private FaceEmbedding embed(Registered r, String fingerprint) {
        FaceAiClient.Analysis analysis;
        try {
            analysis = ai.analyze(storage.read(r.storageKey()), r.contentType());
        } catch (RuntimeException e) {
            log.warn("Face gallery image {} not embedded ({})", r.imageId(), e.getClass().getSimpleName());
            return null;
        }
        // The service may have been redeployed with another model since the evidence was analyzed.
        if (!fingerprint.equals(analysis.fingerprint())) return null;
        var usable = analysis.faces().stream().filter(FaceAiClient.Face::usable).toList();
        var e = new FaceEmbedding();
        e.setFaceImageId(r.imageId()); e.setModelFingerprint(fingerprint);
        e.setCreatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        if (usable.size() == 1) { e.setStatus("READY"); e.setVector(FaceAiClient.encode(usable.getFirst().embedding())); }
        else e.setStatus(usable.size() > 1 ? "MULTIPLE_FACES" : analysis.faces().isEmpty() ? "NO_FACE" : "LOW_QUALITY");
        try {
            return write.execute(s -> embeddings.saveAndFlush(e));
        } catch (DataIntegrityViolationException raced) {
            return read.execute(s -> embeddings.findByFaceImageIdInAndModelFingerprint(List.of(r.imageId()), fingerprint)
                    .stream().findFirst().orElse(null));
        }
    }
}
