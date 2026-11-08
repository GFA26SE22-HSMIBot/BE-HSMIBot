package com.hsmibot.media.repository;

import com.hsmibot.media.entity.MediaUploadIntent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

public interface MediaUploadIntentRepository extends JpaRepository<MediaUploadIntent, Long> {
    List<MediaUploadIntent> findByStatusOrderByUpdatedAtAscMediaIdAsc(String status, Pageable page);

    /** Called after locking Media; upload, delete and recovery must use the same lock order. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from MediaUploadIntent i where i.mediaId = :mediaId")
    Optional<MediaUploadIntent> lockByMediaId(@Param("mediaId") Long mediaId);

    /** Return IDs only: recovery must lock and recheck each row inside its own transaction. */
    @Query("select i.mediaId from MediaUploadIntent i where i.status = 'PREPARED' order by i.updatedAt, i.mediaId")
    List<Long> findPreparedMediaIds(Pageable page);
}
