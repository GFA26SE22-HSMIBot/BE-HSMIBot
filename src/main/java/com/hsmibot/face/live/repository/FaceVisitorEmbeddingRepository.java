package com.hsmibot.face.live.repository;

import com.hsmibot.face.live.entity.FaceVisitorEmbedding;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;

public interface FaceVisitorEmbeddingRepository extends JpaRepository<FaceVisitorEmbedding, Long> {
    List<FaceVisitorEmbedding> findByFaceVisitorIdInAndModelFingerprint(Collection<Long> ids, String fingerprint);
    void deleteByFaceVisitorId(Long faceVisitorId);
    @org.springframework.data.jpa.repository.Query(value="select model_fingerprint from face_visitor_embedding where status='READY' order by face_visitor_id desc limit 1", nativeQuery=true)
    java.util.Optional<String> findLatestReadyFingerprint();
}
