package com.hsmibot.media.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** Durable admission and, once prepared, verified staging evidence. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "media_upload_intent")
public class MediaUploadIntent {
    @Id @Column(name = "media_id") private Long mediaId;
    @Column(name = "object_key", nullable = false, length = 512) private String objectKey;
    @Column(name = "staging_token", nullable = false, length = 36) private String stagingToken;
    @Column(name = "content_type", length = 128) private String contentType;
    @Column(name = "size_bytes") private Long sizeBytes;
    @Column(name = "sha256", length = 64) private String sha256;
    @Column(name = "status", nullable = false, length = 16) private String status;
    @Column(name = "created_at", nullable = false, precision = 6) private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false, precision = 6) private LocalDateTime updatedAt;
}
