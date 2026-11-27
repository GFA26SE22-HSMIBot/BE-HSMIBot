package com.hsmibot.alert.repository;

import com.hsmibot.alert.entity.AlertObservationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AlertObservationRepository extends JpaRepository<AlertObservationEntity, Long> {
    Optional<AlertObservationEntity> findByObservationKey(String observationKey);
    List<AlertObservationEntity> findByAlertAlertIdOrderByObservedAtAsc(Long alertId);
}
