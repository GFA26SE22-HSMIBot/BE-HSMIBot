package com.hsmibot.support;

import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import jakarta.persistence.EntityManagerFactory;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.workflow.service.WorkflowService;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.account.entity.Account;

/** Seeds an already-persisted pre-V60 snapshot; never re-enables retired actions on the public API. */
public final class LegacyCaptureMissionFixture {
    private LegacyCaptureMissionFixture() {}
    public static Long seed(PlatformTransactionManager manager,ApplicationContext context,
                            Long owner,Long house,Long robot,Long workflow,String name) {
        return new TransactionTemplate(manager).execute(tx->{
            var em=SharedEntityManagerCreator.createSharedEntityManager(context.getBean(EntityManagerFactory.class));
            var snapshot=context.getBean(WorkflowService.class).get(owner,house,workflow);
            var mission=new Mission();mission.setRobot(em.getReference(Robot.class,robot));
            mission.setRequestedBy(em.getReference(Account.class,owner));mission.setWorkflow(em.getReference(Workflow.class,workflow));
            mission.setMissionName(name);mission.setTriggerType("MANUAL");mission.setStatus("QUEUED");
            mission.setCreatedAt(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC));
            mission.setExecutionSnapshot(java.util.Map.of("workflow",snapshot));
            em.persist(mission);em.flush();context.getBean(MissionExecutionService.class).initialize(mission,snapshot);
            return mission.getMissionId();
        });
    }
}
