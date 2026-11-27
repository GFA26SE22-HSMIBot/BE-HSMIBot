package com.hsmibot.alert.repository;

import com.hsmibot.alert.entity.AlertSeverityHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AlertSeverityHistoryRepository extends JpaRepository<AlertSeverityHistory, Long> {
    List<AlertSeverityHistory> findByAlertAlertIdOrderByChangedAtAsc(Long alertId);
}
