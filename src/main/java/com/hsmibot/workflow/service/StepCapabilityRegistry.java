package com.hsmibot.workflow.service;

import org.springframework.stereotype.Component;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** Business catalog is distinct from installed execution handlers and live robot capabilities. */
@Component @lombok.RequiredArgsConstructor
public class StepCapabilityRegistry {
    private final com.hsmibot.mission.execution.StepHandlerRegistry handlers;
    public record Capability(
        @io.swagger.v3.oas.annotations.media.Schema(description="Step Type chuẩn GFA",example="NAVIGATE") String type,
        @io.swagger.v3.oas.annotations.media.Schema(description="Action chuẩn GFA",example="MOVE_TO_POINT") String action,
        @io.swagger.v3.oas.annotations.media.Schema(description="Lớp chịu trách nhiệm; CONDITION cần chốt placement",example="ROBOT") String owner,
        @io.swagger.v3.oas.annotations.media.Schema(description="BE có handler; không chứng minh adapter khả dụng hoặc Robot đã nghiệm thu") boolean executable) {}
    public List<Capability> catalog() {
        var result=new ArrayList<Capability>();
        add(result,"NAVIGATE","ROBOT","MOVE_TO_POINT","PATROL_ZONE","DOCK");
        add(result,"SENSE_AND_DETECT","ROBOT","ANALYZE_VISION","READ_ENVIRONMENT");
        add(result,"EXECUTE_ACTION","ROBOT","CAPTURE_MEDIA","PLAY_AUDIO");
        add(result,"NOTIFY","BACKEND","PUSH_ALERT","LOG_EVENT");
        add(result,"CONDITION","BACKEND_OR_ROBOT","CHECK_IF","WAIT");
        add(result,"COMMUNICATE","ROBOT","RECEIVE_COMMAND");
        return List.copyOf(result);
    }
    private void add(List<Capability> result,String type,String owner,String... actions) {
        for(var action:actions)result.add(new Capability(type,action,owner,handlers.supports(type,action)));
    }
    public void requireExecutable(String type,String action) {
        if(catalog().stream().noneMatch(c->c.type().equals(type)&&c.action().equals(action)&&c.executable()))
            throw error(409,"WORKFLOW_ACTION_NOT_EXECUTABLE","Chưa có handler thực thi: "+type+"/"+action);
    }
}
