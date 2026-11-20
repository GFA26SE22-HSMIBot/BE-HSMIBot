package com.hsmibot.face.live;

import com.hsmibot.face.live.dto.LiveRecognitionDtos.VisitorView;
import com.hsmibot.face.live.entity.FaceVisitor;
import com.hsmibot.face.live.repository.FaceVisitorEmbeddingRepository;
import com.hsmibot.face.live.repository.FaceVisitorRepository;
import com.hsmibot.face.live.repository.FaceVisitorImageRepository;
import com.hsmibot.face.live.entity.FaceVisitorImage;
import com.hsmibot.face.live.entity.FaceVisitorEmbedding;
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
import org.springframework.scheduling.annotation.Scheduled;
import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class FaceVisitorService {
    private static final Logger log = LoggerFactory.getLogger(FaceVisitorService.class);
    private final HouseAccess access;
    private final FaceVisitorRepository visitors;
    private final FaceVisitorEmbeddingRepository embeddings;
    private final FaceVisitorImageRepository images;
    private final PrivateFaceStorage storage;
    private final FaceAiClient ai;
    private final HouseRealtimePublisher realtime;

    public FaceVisitorService(HouseAccess access, FaceVisitorRepository visitors,
            FaceVisitorEmbeddingRepository embeddings, FaceVisitorImageRepository images, PrivateFaceStorage storage,
            FaceAiClient ai, HouseRealtimePublisher realtime) {
        this.access = access;
        this.visitors = visitors;
        this.embeddings = embeddings;
        this.images = images;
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
    public VisitorView register(Long accountId, Long houseId, String displayName, Instant validUntil, List<MultipartFile> files) {
        var owner = access.owner(accountId, houseId);
        if (displayName == null || displayName.isBlank() || displayName.length() > 120) {
            throw error(400, "INVALID_REQUEST", "Tên visitor phải từ 1 đến 120 ký tự.");
        }
        if (validUntil != null && !validUntil.isAfter(Instant.now())) {
            throw error(400, "INVALID_REQUEST", "Thời hạn visitor phải ở tương lai.");
        }
        // Absent optional parts arrive as null; an empty file is a real (bad) upload and is rejected.
        var photos = files == null ? List.<MultipartFile>of() : files.stream().filter(java.util.Objects::nonNull).toList();
        if (photos.isEmpty() || !FaceAiClient.validSetSize(photos.size()) || photos.stream().anyMatch(MultipartFile::isEmpty)) {
            throw error(400, "FACE_ENROLLMENT_COUNT", "Visitor chỉ cần 1 ảnh khuôn mặt rõ nét, nhìn thẳng.");
        }
        var prepared = photos.stream().map(storage::prepare).toList();
        var keys = new java.util.ArrayList<String>();
        try {
            for (var image : prepared) keys.add(storage.writeVisitor(image, houseId));
        } catch (RuntimeException failure) {
            keys.forEach(key -> { try { storage.delete(key); } catch (Exception ignored) {} });
            throw failure;
        }
        var now = Instant.now();
        var v = new FaceVisitor();
        v.setHouse(owner.getHouse());
        v.setDisplayName(displayName.trim());
        v.setStatus("PENDING");
        v.setValidUntil(validUntil);
        v.setStorageKey(keys.getFirst());
        v.setContentType(prepared.getFirst().contentType());
        v.setSizeBytes(prepared.getFirst().bytes().length);
        v.setWidth(prepared.getFirst().width());
        v.setHeight(prepared.getFirst().height());
        v.setCreatedBy(owner.getAccount());
        v.setCreatedAt(now);
        v.setUpdatedAt(now);
        visitors.saveAndFlush(v);
        for (int i = 0; i < prepared.size(); i++) {
            var image = new FaceVisitorImage();
            image.setFaceVisitorId(v.getFaceVisitorId());
            image.setSourceSlot(i + 1);
            image.setStorageKey(keys.get(i));
            image.setContentType(prepared.get(i).contentType());
            image.setSizeBytes(prepared.get(i).bytes().length);
            image.setWidth(prepared.get(i).width());
            image.setHeight(prepared.get(i).height());
            image.setCreatedAt(now);
            images.save(image);
        }
        try {
            activate(v, prepared.stream().map(PrivateFaceStorage.Prepared::bytes).toList());
        } catch (FaceAiClient.UnavailableException unavailable) {
            log.warn("Visitor {} pending because AI is unavailable", v.getFaceVisitorId());
        } catch (FaceAiClient.RejectedException rejected) {
            keys.forEach(key -> { try { storage.delete(key); } catch (Exception ignored) {} });
            throw error(400, rejected.code(), rejected.getMessage());
        }

        realtime.memberEvent(houseId, "visitor.registered", Map.of(
                "faceVisitorId", v.getFaceVisitorId(),
                "displayName", v.getDisplayName(),
                "status", v.getStatus()));
        return VisitorView.of(v);
    }

    private void activate(FaceVisitor visitor, List<byte[]> bytes) {
        var enrollment = ai.enroll(bytes);
        if (enrollment.embeddings().size() != bytes.size() || enrollment.embeddings().stream()
                .anyMatch(vector -> vector == null || vector.length != FaceAiClient.EMBEDDING_SIZE)) {
            throw new FaceAiClient.UnavailableException("AI_CONTRACT_INVALID");
        }
        embeddings.deleteByFaceVisitorId(visitor.getFaceVisitorId());
        for (int i = 0; i < bytes.size(); i++) {
            var emb = new FaceVisitorEmbedding();
            emb.setFaceVisitorId(visitor.getFaceVisitorId());
            emb.setSourceSlot(i + 1);
            emb.setModelFingerprint(enrollment.fingerprint());
            emb.setStatus("READY");
            emb.setVector(FaceAiClient.encode(enrollment.embeddings().get(i)));
            emb.setCreatedAt(Instant.now());
            embeddings.save(emb);
        }
        visitor.setStatus("ACTIVE");
        visitor.setUpdatedAt(Instant.now());
    }

    @Scheduled(fixedDelayString = "${app.face.visitor.retry-ms:30000}")
    @Transactional
    public void retryPending() {
        if (!ai.configured()) return;
        for (var visitor : visitors.findByStatusOrderByUpdatedAtAsc("PENDING").stream().limit(10).toList()) {
            try {
                var stored = images.findByFaceVisitorIdOrderBySourceSlot(visitor.getFaceVisitorId());
                if (FaceAiClient.validSetSize(stored.size())) activate(visitor, stored.stream().map(i -> storage.read(i.getStorageKey())).toList());
            } catch (FaceAiClient.UnavailableException unavailable) {
                return;
            } catch (FaceAiClient.RejectedException rejected) {
                log.warn("Pending visitor {} rejected on retry: {}", visitor.getFaceVisitorId(), rejected.code());
                visitor.setStatus("REJECTED");
                visitor.setUpdatedAt(Instant.now());
            }
        }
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
