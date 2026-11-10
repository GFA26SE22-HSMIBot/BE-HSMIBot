package com.hsmibot.face.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

@Entity @Table(name="face_gallery_sync_ack") @Getter @Setter @NoArgsConstructor
public class FaceGallerySyncAck {
    @Id @Column(name="robot_id") private Long robotId;
    @Column(nullable=false) private Long houseId;
    @Column(nullable=false,length=64) private String galleryVersion;
    @Column(nullable=false,length=20) private String state;
    @Column(nullable=false) private int imageCount;
    @Column(length=64) private String modelFingerprint;
    @Column(length=40) private String errorCode;
    @Column(nullable=false) private Instant reportedAt;
}
