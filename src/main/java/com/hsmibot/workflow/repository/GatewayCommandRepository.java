package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.GatewayCommand;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import java.util.*;
public interface GatewayCommandRepository extends JpaRepository<GatewayCommand,Long> {
 @Query("select distinct c.missionStep.missionTask.mission.missionId from GatewayCommand c where c.transport='MQTT' and c.status in ('QUEUED','DELIVERED','RECEIVED') order by c.missionStep.missionTask.mission.missionId")
 List<Long> mqttPendingMissions(Pageable page);
 @Query("select c.missionStep.missionTask.mission.missionId from GatewayCommand c where c.commandId=:id")
 Optional<Long> missionId(@Param("id") Long id);
 @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
 @Query("select c from GatewayCommand c where c.commandId=:id") Optional<GatewayCommand> lockById(@Param("id") Long id);
 Optional<GatewayCommand> findByMissionStepMissionStepId(Long id);
 @Query("select c from GatewayCommand c where c.missionStep.missionTask.mission.missionId=:id order by c.commandId")
 List<GatewayCommand> forMission(@Param("id") Long id);
 /** Read-only graph for a duplicate RESULT_ACK. No mission or media lock. */
 @Query("select c from GatewayCommand c join fetch c.missionStep s join fetch s.missionTask t join fetch t.mission where c.commandId=:id")
 Optional<GatewayCommand> findForReplay(@Param("id") Long id);
}
