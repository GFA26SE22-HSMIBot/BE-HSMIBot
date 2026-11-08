package com.hsmibot.media.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import java.util.UUID;
import java.time.LocalDateTime;

/** Read-only identity projection of the V58 operation ledger. */
@Entity
@Immutable
@Table(name = "media_storage_operation")
public class MediaStorageOperation {
    @Id @Column(name = "operation_id") private UUID operationId;
    @Column(name = "media_id", nullable = false) private Long mediaId;
    @Column(name = "generation", nullable = false) private Long generation;
    @Column(name = "attempt_token", nullable = false) private UUID attemptToken;
    @Column(name = "staging_token") private UUID stagingToken;
    @Column(name = "object_key", nullable = false, length = 512) private String objectKey;
    @Column(name = "operation_type", nullable = false, length = 6) private String operationType;
    @Column(name = "status", nullable = false, length = 32) private String status;
    @Column(name = "accounting_status", nullable = false, length = 7) private String accountingStatus;
    @Column(name = "expected_size") private Long expectedSize;
    @Column(name = "expected_sha256", length = 64) private String expectedSha256;
    @Column(name = "content_type", length = 128) private String contentType;
    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false) private LocalDateTime updatedAt;
    @Column(name = "completed_at") private LocalDateTime completedAt;
    @Column(name = "accounting_applied_at") private LocalDateTime accountingAppliedAt;
    protected MediaStorageOperation() {}
    public UUID getOperationId() { return operationId; }
    public Long getMediaId() { return mediaId; }
    public Long getGeneration() { return generation; }
    public UUID getAttemptToken() { return attemptToken; }
    public UUID getStagingToken() { return stagingToken; }
    public String getObjectKey() { return objectKey; }
    public String getOperationType() { return operationType; }
    public String getStatus() { return status; }
    public String getAccountingStatus() { return accountingStatus; }
    public Long getExpectedSize() { return expectedSize; }
    public String getExpectedSha256() { return expectedSha256; }
    public String getContentType() { return contentType; }
}
