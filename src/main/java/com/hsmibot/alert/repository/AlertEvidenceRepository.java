package com.hsmibot.alert.repository;

import com.hsmibot.alert.entity.AlertEvidence;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AlertEvidenceRepository extends JpaRepository<AlertEvidence, AlertEvidence.AlertEvidenceId> {
    @EntityGraph(attributePaths = "media")
    List<AlertEvidence> findByAlertAlertIdOrderBySortOrderAsc(Long alertId);
    @EntityGraph(attributePaths = "media")
    List<AlertEvidence> findByAlertAlertIdInOrderBySortOrderAsc(List<Long> alertIds);
    Optional<AlertEvidence> findByAlertAlertIdAndMediaMediaId(Long alertId, Long mediaId);
    boolean existsByAlertAlertIdAndMediaMediaId(Long alertId, Long mediaId);
    long countByAlertAlertId(Long alertId);
    long countByMediaMediaId(Long mediaId);
    long deleteByMediaMediaId(Long mediaId);
    void deleteByAlertAlertIdAndMediaMediaId(Long alertId, Long mediaId);
}
