package com.hsmibot.face.live;

import com.hsmibot.face.live.dto.LiveRecognitionDtos.VisitorView;
import com.hsmibot.face.live.entity.FaceVisitor;
import com.hsmibot.face.live.repository.FaceVisitorEmbeddingRepository;
import com.hsmibot.face.live.repository.FaceVisitorRepository;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.service.PrivateFaceStorage;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.realtime.HouseRealtimePublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class FaceVisitorService {
    private static final Logger log = LoggerFactory.getLogger(FaceVisitorService.class);
    private final HouseAccess access;
    private final FaceVisitorRepository visitors;
    private final FaceVisitorEmbeddingRepository embeddings;
    private final PrivateFaceStorage storage;
    private final FaceAiClient ai;
    private final HouseRealtimePublisher realtime;

    public FaceVisitorService(HouseAccess access, FaceVisitorRepository visitors,
            FaceVisitorEmbeddingRepository embeddings, PrivateFaceStorage storage,
            FaceAiClient ai, HouseRealtimePublisher realtime) {
        this.access = access;
        this.visitors = visitors;
        this.embeddings = embeddings;
        this.storage = storage;
        this.ai = ai;
        this.realtime = realtime;
    }

    @Transactional(readOnly = true)
    public List<VisitorView> list(Long accountId, Long houseId) {
        access.member(accountId, houseId);
        return visitors.findByHouseHouseIdOrderByCreatedAtDesc(houseId).stream().map(VisitorView::of).toList();
    }

    /**
     * Store-first visitor registration: persist the photo as ACTIVE, then best-effort analyze.
     * Live gallery can lazy-embed later via {@link LiveGalleryService} if AI is down now.
     */
    @Transactional
    public VisitorView register(Long accountId, Long houseId, String displayName, Instant validUntil, MultipartFile file) {
        var owner = access.owner(accountId, houseId);
        if (displayName == null || displayName.isBlank() || displayName.length() > 120) {
            throw error(400, "INVALID_REQUEST", "Tên visitor phải từ 1 đến 120 ký tự.");
        }
        if (validUntil != null && !validUntil.isAfter(Instant.now())) {
            throw error(400, "INVALID_REQUEST", "Thời hạn visitor phải ở tương lai.");
        }
        var prepared = storage.prepare(file);
        String key = storage.writeVisitor(prepared, houseId);
        var now = Instant.now();
        var v = new FaceVisitor();
        v.setHouse(owner.getHouse());
        v.setDisplayName(displayName.trim());
        v.setStatus("ACTIVE");
        v.setValidUntil(validUntil);
        v.setStorageKey(key);
        v.setContentType(prepared.contentType());
        v.setSizeBytes(prepared.bytes().length);
        v.setWidth(prepared.width());
        v.setHeight(prepared.height());
        v.setCreatedBy(owner.getAccount());
        v.setCreatedAt(now);
        v.setUpdatedAt(now);
        visitors.saveAndFlush(v);

        if (ai.configured()) {
            try {
                var analysis = ai.analyze(prepared.bytes(), prepared.contentType());
                var usable = analysis.faces().stream().filter(FaceAiClient.Face::usable).toList();
                if (usable.isEmpty()) usable = analysis.faces().stream()
                        .filter(f -> f.embedding() != null).toList();
                var emb = new com.hsmibot.face.live.entity.FaceVisitorEmbedding();
                emb.setFaceVisitorId(v.getFaceVisitorId());
                emb.setModelFingerprint(analysis.fingerprint());
                emb.setCreatedAt(now);
                if (!usable.isEmpty() && usable.getFirst().embedding() != null) {
                    emb.setStatus("READY");
                    emb.setVector(FaceAiClient.encode(usable.getFirst().embedding()));
                } else {
                    emb.setStatus(analysis.faces().isEmpty() ? "NO_FACE" : "LOW_QUALITY");
                }
                embeddings.save(emb);
            } catch (FaceAiClient.UnavailableException e) {
                log.warn("Visitor {} stored without embedding (AI unavailable)", v.getFaceVisitorId());
            }
        } else {
            log.warn("Visitor {} stored without embedding (AI not configured)", v.getFaceVisitorId());
        }

        realtime.memberEvent(houseId, "visitor.registered", Map.of(
                "faceVisitorId", v.getFaceVisitorId(),
                "displayName", v.getDisplayName(),
                "status", v.getStatus()));
        return VisitorView.of(v);
    }

    @Transactional
    public VisitorView revoke(Long accountId, Long houseId, Long visitorId) {
        access.owner(accountId, houseId);
        var v = visitors.findByFaceVisitorIdAndHouseHouseId(visitorId, houseId)
                .orElseThrow(() -> error(404, "VISITOR_NOT_FOUND", "Không tìm thấy visitor."));
        if ("REVOKED".equals(v.getStatus())) return VisitorView.of(v);
        v.setStatus("REVOKED");
        v.setRevokedAt(Instant.now());
        v.setUpdatedAt(Instant.now());
        // Drop embedding so live gallery cannot keep labeling VISITOR after revoke.
        embeddings.deleteByFaceVisitorId(v.getFaceVisitorId());
        realtime.memberEvent(houseId, "visitor.revoked", Map.of(
                "faceVisitorId", v.getFaceVisitorId(),
                "displayName", v.getDisplayName(),
                "status", v.getStatus()));
        return VisitorView.of(v);
    }
}
