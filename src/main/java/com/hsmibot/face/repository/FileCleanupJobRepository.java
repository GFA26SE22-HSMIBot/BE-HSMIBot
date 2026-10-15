package com.hsmibot.face.repository;
import com.hsmibot.face.entity.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface FileCleanupJobRepository extends JpaRepository<FileCleanupJob,Long> {
Optional<FileCleanupJob> findByStorageKey(String key);
List<FileCleanupJob> findTop20ByNextAttemptAtLessThanEqualOrderByJobId(java.time.Instant now);
@Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select j from FileCleanupJob j where j.jobId=:id") Optional<FileCleanupJob> lock(@Param("id") Long id);
}
