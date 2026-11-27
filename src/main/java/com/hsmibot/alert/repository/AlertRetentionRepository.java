package com.hsmibot.alert.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import com.hsmibot.alert.entity.Alert;

import java.util.List;

/**
 * Native queries for alert retention: identify excess alert ids per house without hydrating entities.
 */
@Repository
public interface AlertRetentionRepository extends JpaRepository<Alert, Long> {

    @Query(value = """
            SELECT DISTINCT a.house_id
            FROM alert a
            WHERE a.house_id IS NOT NULL
            ORDER BY a.house_id
            """, nativeQuery = true)
    List<Long> findDistinctHouseIds();

    /**
     * Alerts beyond the newest {@code keep} for one house. Stable order: created_at DESC, alert_id DESC.
     * Returns only ids so callers never load full Alert rows into RAM.
     */
    @Query(value = """
            SELECT ranked.alert_id
            FROM (
                SELECT a.alert_id,
                       ROW_NUMBER() OVER (
                           ORDER BY a.created_at DESC NULLS LAST, a.alert_id DESC
                       ) AS rn
                FROM alert a
                WHERE a.house_id = :houseId
            ) ranked
            WHERE ranked.rn > :keep
            ORDER BY ranked.rn
            """, nativeQuery = true)
    List<Long> findExcessAlertIds(@Param("houseId") Long houseId, @Param("keep") int keep);

    @Query(value = """
            SELECT COUNT(*)
            FROM alert a
            WHERE a.house_id = :houseId
            """, nativeQuery = true)
    long countByHouseId(@Param("houseId") Long houseId);
}
