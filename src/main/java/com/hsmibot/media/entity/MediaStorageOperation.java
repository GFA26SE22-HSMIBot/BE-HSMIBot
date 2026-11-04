package com.hsmibot.media.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import java.util.UUID;

/** Read-only identity projection of the V58 operation ledger. */
@Entity
@Immutable
@Table(name = "media_storage_operation")
public class MediaStorageOperation {
    @Id @Column(name = "operation_id") private UUID operationId;
    @Column(name = "media_id", nullable = false) private Long mediaId;
    @Column(name = "generation", nullable = false) private Long generation;
    @Column(name = "attempt_token", nullable = false) private UUID attemptToken;
    @Column(name = "operation_type", nullable = false, length = 6) private String operationType;
    @Column(name = "status", nullable = false, length = 32) private String status;
    @Column(name = "accounting_status", nullable = false, length = 7) private String accountingStatus;
    protected MediaStorageOperation() {}
    public UUID getOperationId() { return operationId; }
    public Long getMediaId() { return mediaId; }
    public Long getGeneration() { return generation; }
    public UUID getAttemptToken() { return attemptToken; }
    public String getOperationType() { return operationType; }
    public String getStatus() { return status; }
    public String getAccountingStatus() { return accountingStatus; }
}
