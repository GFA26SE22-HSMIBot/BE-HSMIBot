package com.hsmibot.safety.repository;

import com.hsmibot.safety.entity.SafetyEvaluation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SafetyEvaluationRepository extends JpaRepository<SafetyEvaluation, Long> {
    boolean existsByMissionStep_MissionStepId(Long missionStepId);
    List<SafetyEvaluation> findByMission_MissionId(Long missionId);
}
