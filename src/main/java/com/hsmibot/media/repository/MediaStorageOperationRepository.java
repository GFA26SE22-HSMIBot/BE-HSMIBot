package com.hsmibot.media.repository;

import com.hsmibot.media.entity.MediaStorageOperation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.UUID;

public interface MediaStorageOperationRepository extends JpaRepository<MediaStorageOperation, UUID> {
    List<MediaStorageOperation> findByMediaIdOrderByGenerationAsc(Long mediaId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from MediaStorageOperation o where o.mediaId = :id order by o.generation")
    List<MediaStorageOperation> lockByMediaId(@Param("id") Long mediaId);
}
