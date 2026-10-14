package com.hsmibot.face.entity;
import jakarta.persistence.*;
import lombok.*;
import com.hsmibot.common.entity.AuditableEntity;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="face_image")
public class FaceImage extends AuditableEntity {
@Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="image_id") private Long imageId;
@ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="face_profile_id", nullable=false) private FaceProfile profile;
@Column(nullable=false, unique=true) private String storageKey;
@Column(nullable=false) private String contentType;
@Column(nullable=false) private long sizeBytes;
@Column(nullable=false) private int width;
@Column(nullable=false) private int height;
@Enumerated(EnumType.STRING) @Column(nullable=false) private ImageStatus status;
@ManyToOne(fetch=FetchType.LAZY) @JoinColumn(name="uploaded_by_account_id", nullable=false) private com.hsmibot.account.entity.Account uploadedBy;
}
