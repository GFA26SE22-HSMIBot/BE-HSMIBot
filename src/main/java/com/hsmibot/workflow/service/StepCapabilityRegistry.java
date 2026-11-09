package com.hsmibot.workflow.service;

import com.hsmibot.mission.execution.StepHandlerRegistry;
import org.springframework.stereotype.Component;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** Business catalog with owners from {@link CapabilityRegistry} and executability from installed handlers; neither proves a live robot. */
@Component
public class StepCapabilityRegistry {
    private static final Map<String,List<String>> ORDER=orderedCatalog();

    public record Capability(
        @io.swagger.v3.oas.annotations.media.Schema(description="Step Type chuẩn GFA",example="NAVIGATE") String type,
        @io.swagger.v3.oas.annotations.media.Schema(description="Action chuẩn GFA",example="MOVE_TO_POINT") String action,
        @io.swagger.v3.oas.annotations.media.Schema(description="Lớp thực thi: ROBOT hoặc BACKEND",example="ROBOT") String owner,
        @io.swagger.v3.oas.annotations.media.Schema(description="BE có handler; không chứng minh adapter khả dụng hoặc Robot đã nghiệm thu") boolean executable) {}

    private final CapabilityRegistry registry;
    private final StepHandlerRegistry handlers;
    public StepCapabilityRegistry(CapabilityRegistry registry,StepHandlerRegistry handlers) {
        this.registry=registry;this.handlers=handlers;
        for(var h:handlers.all())if((!registry.supports(h.type(),h.action()) && !legacyCapture(h.type(),h.action()))||registry.owner(h.action())!=h.owner())
            throw new IllegalStateException("Handler "+h.type()+"/"+h.action()+" disagrees with the capability catalog");
    }
    public List<Capability> catalog() {
        var result=new ArrayList<Capability>();
        ORDER.forEach((type,actions)->{for(var action:actions)result.add(new Capability(type,action,registry.owner(action).name(),handlers.executable(type,action)));});
        return List.copyOf(result);
    }
    public void requireExecutable(String type,String action) {
        if(legacyCapture(type,action))throw error(409,"WORKFLOW_ACTION_RETIRED","CAPTURE_MEDIA moved to the independent capture API.");
        if(!handlers.executable(type,action))throw error(409,"WORKFLOW_ACTION_NOT_EXECUTABLE","Chưa có handler thực thi: "+type+"/"+action);
    }
    private static Map<String,List<String>> orderedCatalog() {
        var order=new LinkedHashMap<String,List<String>>();
        order.put("NAVIGATE",List.of("MOVE_TO_POINT","PATROL_ZONE","DOCK"));
        order.put("SENSE_AND_DETECT",List.of("ANALYZE_VISION","READ_ENVIRONMENT"));
        order.put("EXECUTE_ACTION",List.of("PLAY_AUDIO"));
        order.put("NOTIFY",List.of("PUSH_ALERT","LOG_EVENT"));
        order.put("CONDITION",List.of("CHECK_IF","WAIT"));
        order.put("COMMUNICATE",List.of("RECEIVE_COMMAND"));
        return Collections.unmodifiableMap(order);
    }
    private static boolean legacyCapture(String type,String action){return "EXECUTE_ACTION".equals(type)&&"CAPTURE_MEDIA".equals(action);}
}
