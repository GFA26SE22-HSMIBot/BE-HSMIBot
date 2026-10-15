package com.hsmibot.face.entity;
import jakarta.persistence.*;
import lombok.*;
import com.hsmibot.common.entity.AuditableEntity;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="file_cleanup_job")
public class FileCleanupJob extends AuditableEntity {
@Id @GeneratedValue(strategy=GenerationType.IDENTITY) @Column(name="job_id") private Long jobId;
@Column(nullable=false, unique=true) private String storageKey;
private Long imageId;
@Column(nullable=false) private int attempts;
@Column(nullable=false) private java.time.Instant nextAttemptAt;
}
