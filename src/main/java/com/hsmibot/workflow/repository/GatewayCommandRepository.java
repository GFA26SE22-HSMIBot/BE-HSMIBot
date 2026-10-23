package com.hsmibot.workflow.repository;
import com.hsmibot.workflow.entity.GatewayCommand; import org.springframework.data.jpa.repository.*; import org.springframework.data.repository.query.Param; import java.time.LocalDateTime; import java.util.*;
public interface GatewayCommandRepository extends JpaRepository<GatewayCommand,Long>{@Query("select c.commandId from GatewayCommand c where c.transport='MQTT' and c.status in ('QUEUED','DELIVERED') order by c.commandId")
 List<Long> mqttPending(org.springframework.data.domain.Pageable page);
 @Query("select c.stepRun.taskRun.workflowRun.runId from GatewayCommand c where c.commandId=:id")
 Optional<Long> workflowRunId(@Param("id") Long id);
 @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
 @Query("select c from GatewayCommand c where c.commandId=:id")
 Optional<GatewayCommand> lockById(@Param("id") Long id);
 Optional<GatewayCommand> findByStepRunStepRunId(Long id); @Query("select c from GatewayCommand c where c.robot.robotId=:robot and c.transport='HTTP' and c.status='QUEUED' and c.expiresAt>:now order by c.commandId") List<GatewayCommand> poll(@Param("robot")Long robot,@Param("now")LocalDateTime now,org.springframework.data.domain.Pageable page);}
