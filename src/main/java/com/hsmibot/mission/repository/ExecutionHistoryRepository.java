package com.hsmibot.mission.repository;
import com.hsmibot.mission.entity.ExecutionHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.*;
public interface ExecutionHistoryRepository extends JpaRepository<ExecutionHistory,Long> {
    boolean existsByMissionIdAndKind(Long missionId,String kind);
    Page<ExecutionHistory> findByMissionIdOrderByIdAsc(Long missionId,Pageable page);
}
