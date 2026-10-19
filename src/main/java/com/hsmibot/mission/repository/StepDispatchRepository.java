package com.hsmibot.mission.repository;
import com.hsmibot.mission.entity.StepDispatch;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface StepDispatchRepository extends JpaRepository<StepDispatch,String> {
    @org.springframework.data.jpa.repository.Query("select d.missionId from StepDispatch d where d.dispatchId=:id")
    Optional<Long> missionId(@org.springframework.data.repository.query.Param("id") String id);
    List<StepDispatch> findByMissionIdOrderByCreatedAt(Long missionId);
    List<StepDispatch> findByStatusIn(Collection<String> statuses);
}
