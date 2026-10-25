package com.hsmibot.workflow.library;
import com.hsmibot.workflow.library.LibraryDtos.*;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.service.WorkflowService;
import com.hsmibot.workflow.repository.WorkflowRepository;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.security.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.*;
import jakarta.validation.Validator;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.type.TypeReference;
import java.time.Clock;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;
@Service @Transactional
public class WorkflowLibraryService {
    private final SystemAccess system;private final HouseAccess access;private final SecurityAudit audit;private final LibraryDefinitionRepository definitions;
    private final LibraryVersionRepository versions;private final HouseWorkflowBindingRepository bindings;private final WorkflowService workflows;
    private final WorkflowRepository workflowRepo;private final JsonMapper json;private final Validator validator;private final Clock clock;
    public WorkflowLibraryService(SystemAccess system,HouseAccess access,SecurityAudit audit,LibraryDefinitionRepository definitions,LibraryVersionRepository versions,HouseWorkflowBindingRepository bindings,WorkflowService workflows,WorkflowRepository workflowRepo,JsonMapper json,Validator validator,Clock clock){
        this.system=system;this.access=access;this.audit=audit;this.definitions=definitions;this.versions=versions;this.bindings=bindings;this.workflows=workflows;this.workflowRepo=workflowRepo;this.json=json;this.validator=validator;this.clock=clock;}
    public LibraryDefinition create(Long id,DefinitionWrite b){system.admin(id);var d=new LibraryDefinition();d.setDefinitionKey(b.key());d.setName(b.name());d.setCreatedAt(clock.instant());definitions.saveAndFlush(d);audit.record(id,"WORKFLOW_DEFINITION_CREATED","WORKFLOW_DEFINITION",d.getDefinitionId(),null);return d;}
    public Page<LibraryDefinition> definitions(Long id,int page,int size){system.admin(id);return definitions.findAll(page(page,size));}
    public List<LibraryVersion> versions(Long id,Long did){system.admin(id);return versions.findByDefinitionIdOrderByVersionNoDesc(did);}
    public LibraryVersion version(Long id,Long did,Blueprint b){
        system.admin(id);definitions.lock(did).orElseThrow(()->error(404,"DEFINITION_NOT_FOUND","Không tìm thấy Definition."));validate(b);
        int next=versions.findByDefinitionIdOrderByVersionNoDesc(did).stream().mapToInt(LibraryVersion::getVersionNo).max().orElse(0)+1;
        var v=new LibraryVersion();v.setDefinitionId(did);v.setVersionNo(next);v.setStatus("DRAFT");v.setDefinitionDocument(document(b));v.setCreatedAt(clock.instant());versions.saveAndFlush(v);
        audit.record(id,"WORKFLOW_VERSION_CREATED","WORKFLOW_VERSION",v.getVersionId(),null);return v;
    }
    public LibraryVersion update(Long id,Long did,Long vid,Blueprint b){system.admin(id);var v=locked(did,vid);if(!"DRAFT".equals(v.getStatus()))throw error(409,"VERSION_IMMUTABLE","Chỉ DRAFT được sửa.");validate(b);v.setDefinitionDocument(document(b));audit.record(id,"WORKFLOW_VERSION_UPDATED","WORKFLOW_VERSION",vid,null);return versions.save(v);}
    public LibraryVersion publish(Long id,Long did,Long vid){system.admin(id);var v=locked(did,vid);if(!"DRAFT".equals(v.getStatus()))throw error(409,"VERSION_STATE_CONFLICT","Chỉ DRAFT được phát hành.");validate(blueprint(v));v.setStatus("PUBLISHED");audit.record(id,"WORKFLOW_VERSION_PUBLISHED","WORKFLOW_VERSION",vid,null);return versions.save(v);}
    public LibraryVersion withdraw(Long id,Long did,Long vid){system.admin(id);var v=locked(did,vid);if(!"PUBLISHED".equals(v.getStatus()))throw error(409,"VERSION_STATE_CONFLICT","Chỉ PUBLISHED được ngừng cung cấp.");v.setStatus("WITHDRAWN");audit.record(id,"WORKFLOW_VERSION_WITHDRAWN","WORKFLOW_VERSION",vid,null);return versions.save(v);}
    public Page<LibraryVersion> library(Long id,Long houseId,int page,int size){access.owner(id,houseId);return versions.findByStatus("PUBLISHED",page(page,size));}
    public Page<HouseWorkflowBinding> bindings(Long id,Long hid,int page,int size){
        var m=access.member(id,hid);
        var result=m.getRole()==MemberRole.OWNER?bindings.findByHouseId(hid,page(page,size)):bindings.findByHouseIdAndEnabledTrueAndMemberExecutionEnabledTrue(hid,page(page,size));
        return enrichBindings(result);
    }
    public HouseWorkflowBinding bind(Long id,Long hid,Long bid,BindingWrite body){
        access.lock(hid);access.owner(id,hid);var binding=bid==null?new HouseWorkflowBinding():bindings.findByHouseIdAndBindingId(hid,bid).orElseThrow(()->error(404,"BINDING_NOT_FOUND","Không tìm thấy Binding."));
        if(binding.getRevision()!=body.revision())throw error(409,"BINDING_REVISION_CONFLICT","Binding đã thay đổi.");
        var v=versions.lock(body.versionId()).orElseThrow(()->error(404,"VERSION_NOT_FOUND","Không tìm thấy Version."));published(v);
        var bp=blueprint(v);parameters(bp,body.parameters());
        var w=workflows.create(id,hid,bp.workflow());
        for(var t:bp.tasks()){
            var task=workflows.addTask(id,hid,w.workflowId(),t.task());
            for(var s:t.steps()){
                var config=resolve(s.staticConfig(),body.parameters());
                workflows.addStep(id,hid,w.workflowId(),task.taskId(),new StepWrite(s.name(),s.stepType(),s.action(),s.description(),s.timeoutSeconds(),s.retryCount(),s.retryDelaySeconds(),s.status(),config,s.inputContract(),s.outputMapping()));
            }
        }
        workflows.activate(id,hid,w.workflowId());
        binding.setHouseId(hid);binding.setVersionId(v.getVersionId());binding.setWorkflowId(w.workflowId());binding.setParameters(document(body.parameters()));binding.setEnabled(body.enabled());binding.setMemberExecutionEnabled(body.memberExecutionEnabled());
        bindings.saveAndFlush(binding);
        binding.setWorkflowName(w.name());binding.setWorkflowType(w.workflowType());binding.setVersionNo(v.getVersionNo());
        audit.record(id,bid==null?"WORKFLOW_BINDING_CREATED":"WORKFLOW_BINDING_UPDATED","HOUSE",hid,null);return binding;
    }
    private Page<HouseWorkflowBinding> enrichBindings(Page<HouseWorkflowBinding> pageResult){
        if(pageResult.isEmpty()) return pageResult;
        var wfIds=pageResult.getContent().stream().map(HouseWorkflowBinding::getWorkflowId).filter(Objects::nonNull).distinct().toList();
        var wfMap=new HashMap<Long,Workflow>();
        workflowRepo.findAllById(wfIds).forEach(w->wfMap.put(w.getWorkflowId(),w));
        var verIds=pageResult.getContent().stream().map(HouseWorkflowBinding::getVersionId).filter(Objects::nonNull).distinct().toList();
        var verMap=new HashMap<Long,LibraryVersion>();
        versions.findAllById(verIds).forEach(v->verMap.put(v.getVersionId(),v));
        pageResult.getContent().forEach(b->{
            var wf=wfMap.get(b.getWorkflowId());
            if(wf!=null){
                b.setWorkflowName(wf.getWorkflowName());
                b.setWorkflowType(wf.getWorkflowType());
                b.setVersionNo(wf.getVersionNo());
            }
            var ver=verMap.get(b.getVersionId());
            if(ver!=null){
                b.setVersionNo(ver.getVersionNo());
            }
        });
        return pageResult;
    }
    public void disable(Long id,Long hid,Long bid){access.lock(hid);access.owner(id,hid);var b=bindings.findByHouseIdAndBindingId(hid,bid).orElseThrow(()->error(404,"BINDING_NOT_FOUND","Không tìm thấy Binding."));b.setEnabled(false);bindings.save(b);audit.record(id,"WORKFLOW_BINDING_DISABLED","HOUSE",hid,null);}
    public HouseWorkflowBinding executable(Long id,Long hid,Long bid){
        access.lock(hid);
        var member=access.member(id,hid);var b=bindings.findByHouseIdAndBindingId(hid,bid).orElseThrow(()->error(404,"BINDING_NOT_FOUND","Không tìm thấy Binding."));
        if(!b.isEnabled()||(member.getRole()==MemberRole.MEMBER&&!b.isMemberExecutionEnabled()))throw error(403,"BINDING_EXECUTION_DENIED","Binding không cho phép chạy.");
        published(versions.lock(b.getVersionId()).orElseThrow());
        var w=workflowRepo.findByHouseHouseIdAndWorkflowId(hid,b.getWorkflowId()).orElseThrow(()->error(404,"WORKFLOW_NOT_FOUND","Workflow không thuộc House."));
        if(w.getStatus()!=WorkflowStatus.ACTIVE)throw error(409,"WORKFLOW_NOT_ACTIVE","Workflow không hoạt động.");
        // Revalidate current House resources/capabilities for every new Mission.
        var checked=workflows.validate(w.getHouse().getOwnerAccount().getAccountId(),hid,w.getWorkflowId());
        if(!checked.valid())throw error(409,"WORKFLOW_VALIDATION_FAILED",checked.issues().getFirst().message());return b;
    }
    public Map<String,Object> snapshot(Long id,Long hid,HouseWorkflowBinding b){return document(Map.of("bindingId",b.getBindingId(),"versionId",b.getVersionId(),"parameters",b.getParameters(),"workflow",workflows.get(id,hid,b.getWorkflowId())));}
    private LibraryVersion locked(Long did,Long vid){var v=versions.lock(vid).orElseThrow(()->error(404,"VERSION_NOT_FOUND","Không tìm thấy Version."));if(!v.getDefinitionId().equals(did))throw error(404,"VERSION_NOT_FOUND","Version không thuộc Definition.");return v;}
    private void published(LibraryVersion v){if(!"PUBLISHED".equals(v.getStatus()))throw error(409,"VERSION_NOT_PUBLISHED","Version không còn được cung cấp.");}
    private Blueprint blueprint(LibraryVersion v){return json.convertValue(v.getDefinitionDocument(),Blueprint.class);}
    private void validate(Blueprint b){
        if(!validator.validate(b).isEmpty())throw error(400,"INVALID_BLUEPRINT","Cấu trúc thư viện không hợp lệ.");document(b);
        if(!b.workflow().variableContract().isEmpty())throw error(400,"INVALID_BLUEPRINT","Thư viện v1 dùng parameters; variableContract phải rỗng.");
        if(b.tasks().stream().noneMatch(t->t.task().status()==DefinitionStatus.ENABLED && t.steps().stream().anyMatch(step->step.status()==DefinitionStatus.ENABLED)))throw error(400,"INVALID_BLUEPRINT","Cần ít nhất một Task và Step ENABLED.");
        for(var t:b.tasks())for(var s:t.steps()){
            if(!"NAVIGATE".equals(s.stepType())||!Set.of("MOVE_TO_POINT","PATROL_ZONE","DOCK").contains(s.action())||!s.inputContract().isEmpty()||!s.outputMapping().isEmpty())throw error(400,"INVALID_BLUEPRINT","Chỉ hỗ trợ NAVIGATE và contract rỗng trong thư viện v1.");
            var config=s.staticConfig();
            Set<String> allowed="PATROL_ZONE".equals(s.action())?Set.of("schemaVersion","zoneKey","pathPattern","coverageRequired","maxSpeed"):Set.of("schemaVersion","endpointKey","dockEndpointKey","maxSpeed");
            if(!allowed.containsAll(config.keySet()) || !(config.get("schemaVersion") instanceof Number number) || number.doubleValue()!=1.0)throw error(400,"INVALID_BLUEPRINT","Cấu hình action hoặc schemaVersion không hợp lệ.");
            if(config.containsKey("maxSpeed") && !(config.get("maxSpeed") instanceof Map)){
                Object speed=config.get("maxSpeed");if(!(speed instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()<=0||n.doubleValue()>0.20)throw error(400,"INVALID_BLUEPRINT","maxSpeed phải >0 và <=0.20 m/s.");
            }
            if("PATROL_ZONE".equals(s.action()) && !(config.get("pathPattern") instanceof Map) && !Set.of("ZIGZAG","WALL_FOLLOWING").contains(Objects.toString(config.get("pathPattern"),"")))throw error(400,"INVALID_BLUEPRINT","pathPattern không được hỗ trợ.");
            String resource="PATROL_ZONE".equals(s.action())?"zoneKey":"DOCK".equals(s.action())?"dockEndpointKey":"endpointKey";
            Object ref=s.staticConfig().get(resource);if(!(ref instanceof Map<?,?> m)||m.size()!=1||!(m.get("$parameter") instanceof String key)||b.parameters().get(key)!=("zoneKey".equals(resource)?ParameterType.ZONE_KEY:ParameterType.ENDPOINT_KEY))throw error(400,"INVALID_BLUEPRINT","Tài nguyên House phải tham chiếu parameter ENDPOINT_KEY hoặc ZONE_KEY.");
            for(Object value:s.staticConfig().values())if(value instanceof Map<?,?> reference && (reference.size()!=1||!(reference.get("$parameter") instanceof String parameter)||!b.parameters().containsKey(parameter)))throw error(400,"INVALID_BLUEPRINT","Parameter reference không hợp lệ.");
        }
    }
    private void parameters(Blueprint bp,Map<String,Object> values){
        document(values);if(json.writeValueAsString(values).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>32768)throw error(400,"BINDING_PARAMETERS_INVALID","Parameters tối đa 32 KiB.");if(!bp.parameters().keySet().equals(values.keySet()))throw error(400,"BINDING_PARAMETERS_INVALID","Cần đúng tập parameter của Version.");
        bp.parameters().forEach((key,type)->{Object v=values.get(key);boolean valid=switch(type){case STRING,ENDPOINT_KEY,ZONE_KEY->v instanceof String text&&!text.isBlank()&&text.length()<=255;case BOOLEAN->v instanceof Boolean;case INTEGER->v instanceof Integer||v instanceof Long;case NUMBER->v instanceof Number;};if(!valid)throw error(400,"BINDING_PARAMETERS_INVALID","Sai kiểu parameter: "+key);});
    }
    private Map<String,Object> resolve(Map<String,Object> config,Map<String,Object> values){var result=new LinkedHashMap<String,Object>();config.forEach((key,value)->result.put(key,value instanceof Map<?,?> m?values.get(String.valueOf(m.get("$parameter"))):value));return result;}
    private Map<String,Object> document(Object value){var s=json.writeValueAsString(value);if(s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>262144)throw error(400,"INVALID_REQUEST","JSON tối đa 256 KiB.");return json.readValue(s,new TypeReference<Map<String,Object>>(){});}
    private Pageable page(int page,int size){if(page<0||size<1||size>100)throw error(400,"INVALID_REQUEST","page >= 0; size 1..100.");return PageRequest.of(page,size);}
}
