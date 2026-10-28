package com.hsmibot.c7;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.repository.TaskStepRepository;
import com.hsmibot.workflow.service.WorkflowService;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.*;

/** Isolated fixture bootstrap: no robot/account provisioning API or WAIT activation API exists. */
final class C7Fixtures {
    static C7Support.Fixture create(ApplicationContext app) {
        return new TransactionTemplate(app.getBean(PlatformTransactionManager.class)).execute(status -> {
            var a=new Account();a.setEmail("c7-"+UUID.randomUUID()+"@example.test");a.setFullName("C7 isolated owner");
            a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());
            a=app.getBean(AccountRepository.class).saveAndFlush(a);
            long owner=a.getAccountId();
            long house=app.getBean(HouseService.class).create(owner,new HouseWrite("C7 WAIT fixture",null,null)).house().houseId();
            var robot=new Robot();robot.setHouse(app.getBean(HouseRepository.class).findById(house).orElseThrow());
            robot.setRobotName("hsmibot");robot.setSerialNumber("C7-"+UUID.randomUUID());robot.setStatus("OFFLINE");
            robot=app.getBean(RobotRepository.class).saveAndFlush(robot);
            var service=app.getBean(WorkflowService.class);
            var w=service.create(owner,house,new WorkflowWrite("C7 one second WAIT",null,"MQTT_WAIT",false,Map.of()));
            var t=service.addTask(owner,house,w.workflowId(),new TaskWrite("C7 WAIT", "SEQUENCE",null,true,DefinitionStatus.ENABLED));
            var s=service.addStep(owner,house,w.workflowId(),t.taskId(),new StepWrite("C7 WAIT one second","CONDITION","WAIT",null,
                    120,0,0,DefinitionStatus.ENABLED,Map.of("schemaVersion",1,"durationSeconds",1),Map.of(),Map.of()));
            // Legacy execution input has no definition DTO setter. Keep this exception test-only.
            var steps=app.getBean(TaskStepRepository.class);var definition=steps.findById(s.stepId()).orElseThrow();
            definition.setParamIn("{\"duration_seconds\":1}");steps.saveAndFlush(definition);
            // DRAFT is intentionally retained: activation only supports NAVIGATE; runtime create accepts DRAFT.
            return new C7Support.Fixture(owner,robot.getRobotId(),w.workflowId());
        });
    }
}
