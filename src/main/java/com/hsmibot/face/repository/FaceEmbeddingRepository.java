package com.hsmibot.face.repository;
import com.hsmibot.face.entity.FaceEmbedding;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface FaceEmbeddingRepository extends JpaRepository<FaceEmbedding,Long> {
List<FaceEmbedding> findByFaceImageIdInAndModelFingerprint(Collection<Long> images,String fingerprint);
@org.springframework.data.jpa.repository.Query(value="select model_fingerprint from face_embedding where status='READY' order by face_embedding_id desc limit 1", nativeQuery=true)
Optional<String> findLatestReadyFingerprint();
}
