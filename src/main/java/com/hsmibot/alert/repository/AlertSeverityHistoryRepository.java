package com.hsmibot.alert.repository;

import com.hsmibot.alert.entity.AlertSeverityHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface AlertSeverityHistoryRepository extends JpaRepository<AlertSeverityHistory, Long> {
    List<AlertSeverityHistory> findByAlertAlertIdOrderByChangedAtAsc(Long alertId);

    @Query("select h from AlertSeverityHistory h where h.alert.alertId in :alertIds order by h.alert.alertId asc, h.changedAt asc")
    List<AlertSeverityHistory> findAllForAlerts(@Param("alertIds") List<Long> alertIds);
}
