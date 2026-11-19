package com.hsmibot.face.live.repository;

import com.hsmibot.face.live.entity.FaceVisitorImage;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface FaceVisitorImageRepository extends JpaRepository<FaceVisitorImage, Long> {
    List<FaceVisitorImage> findByFaceVisitorIdOrderBySourceSlot(Long visitorId);
}
