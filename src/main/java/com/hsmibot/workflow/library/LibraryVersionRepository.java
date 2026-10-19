package com.hsmibot.workflow.library;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.*;
import jakarta.persistence.LockModeType;
import java.util.*;
public interface LibraryVersionRepository extends JpaRepository<LibraryVersion,Long> {
    List<LibraryVersion> findByDefinitionIdOrderByVersionNoDesc(Long definitionId);
    Page<LibraryVersion> findByStatus(String status,Pageable page);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select v from LibraryVersion v where v.versionId=:id")
    Optional<LibraryVersion> lock(@Param("id") Long id);
}
