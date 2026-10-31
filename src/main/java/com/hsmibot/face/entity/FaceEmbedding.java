package com.hsmibot.face.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
/** 512 float32 (little-endian) ArcFace-style vector of one registered image, for one exact model fingerprint. */
@Getter @Setter @NoArgsConstructor @Entity
@Table(name="face_embedding",uniqueConstraints=@UniqueConstraint(columnNames={"face_image_id","model_fingerprint"}))
public class FaceEmbedding {
@Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="face_embedding_id") private Long faceEmbeddingId;
@Column(name="face_image_id",nullable=false) private Long faceImageId;
@Column(name="model_fingerprint",nullable=false,length=64) private String modelFingerprint;
/** READY, NO_FACE, MULTIPLE_FACES or LOW_QUALITY; only READY carries a vector. */
@Column(name="status",nullable=false,length=16) private String status;
@Column(name="vector",length=2048) private byte[] vector;
@Column(name="created_at",nullable=false) private LocalDateTime createdAt;
}
