package com.hsmibot.mission.execution;

import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import org.springframework.stereotype.Component;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

@Component
public class MoveToPointHandler implements StepExecutionHandler {
    public String type(){return "NAVIGATE";}
    public String action(){return "MOVE_TO_POINT";}
    public Map<String,Object> params(StepView step) {
        if(!step.inputContract().isEmpty() || !step.outputMapping().isEmpty())
            throw error(409,"WORKFLOW_RUNTIME_CONTRACT_UNSUPPORTED","Input/output mapping chưa hỗ trợ trong giai đoạn MOVE_TO_POINT.");
        if(step.retryCount()!=null&&step.retryCount()!=0)
            throw error(409,"WORKFLOW_RETRY_UNSUPPORTED","Chưa hỗ trợ tự retry lệnh di chuyển.");
        var config=step.staticConfig();
        if(!(config.get("endpointKey") instanceof String key)||key.isBlank())
            throw error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","endpointKey là bắt buộc.");
        var params=new LinkedHashMap<String,Object>();params.put("endpoint_id",key);
        if(config.get("maxSpeed")!=null)params.put("max_speed",config.get("maxSpeed"));
        params.put("timeout_seconds",step.timeoutSeconds()==null?120:step.timeoutSeconds());
        return params;
    }
}
