package com.hsmibot.face.repository;
import com.hsmibot.face.entity.FaceEmbedding;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface FaceEmbeddingRepository extends JpaRepository<FaceEmbedding,Long> {
List<FaceEmbedding> findByFaceImageIdInAndModelFingerprint(Collection<Long> images,String fingerprint);
}
