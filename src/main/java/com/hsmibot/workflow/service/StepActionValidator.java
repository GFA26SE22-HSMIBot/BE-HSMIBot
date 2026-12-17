package com.hsmibot.workflow.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.hsmibot.common.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import java.util.*;
import com.hsmibot.workflow.domain.StepAction;

@Component
public class StepActionValidator {
    private final ObjectMapper mapper; private final CapabilityRegistry registry;
    public StepActionValidator(ObjectMapper mapper, CapabilityRegistry registry) { this.mapper=mapper; this.registry=registry; }
    public JsonNode validate(String type, String action, String raw) {
        if("CAPTURE_MEDIA".equalsIgnoreCase(action))throw error("WORKFLOW_ACTION_RETIRED","Use the independent capture API.");
        if (!registry.supports(type, action)) throw error("WORKFLOW_ACTION_UNSUPPORTED", "Step type/action không nằm trong capability registry.");
        final JsonNode n;
        try { n = raw == null || raw.isBlank() ? mapper.createObjectNode() : mapper.readTree(raw); }
        catch (Exception e) { throw error("WORKFLOW_PARAMS_INVALID", "param_in phải là JSON hợp lệ."); }
        if (!n.isObject()) throw error("WORKFLOW_PARAMS_INVALID", "param_in phải là JSON object.");
        var normalizedAction = StepAction.parse(action);
        if (normalizedAction == null) throw error("WORKFLOW_ACTION_UNSUPPORTED", "Action không hợp lệ.");
        switch (normalizedAction) {
            case MOVE_TO_POINT -> { required(n, "endpointKey"); optionalNumberRange(n, "maxSpeed", 0.01, 0.25); }
            case PATROL_ZONE -> { required(n, "zoneKey"); optionalNumberRange(n, "maxSpeed", 0.01, 0.25); if (n.has("dwellSeconds")) positive(n, "dwellSeconds", 30); if (n.has("sensors")) arrayAllowed(n, "sensors", Set.of("SMOKE", "TEMPERATURE", "HUMIDITY", "AIR_QUALITY")); }
            case DOCK -> required(n, "dockEndpointKey");
            case ANALYZE_VISION -> oneOf(n, "mode", Set.of("PERSON_DETECTION","FACE_DETECTION","FACE_RECOGNITION","MOTION"));
            case READ_ENVIRONMENT -> { arrayAllowed(n, "sensors", Set.of("SMOKE", "TEMPERATURE", "HUMIDITY", "AIR_QUALITY")); optionalNumberRange(n, "duration_seconds", 1, 3600); optionalNumberRange(n, "sample_interval_ms", 50, 60000); }
            case CAPTURE_MEDIA -> { oneOf(n, "mode", Set.of("SNAPSHOT","VIDEO","STREAM")); if ("VIDEO".equalsIgnoreCase(n.get("mode").asText())) optionalNumberRange(n, "duration_seconds", 1, 60); if (n.has("storage_required") && !n.get("storage_required").isBoolean()) throw error("WORKFLOW_PARAMS_INVALID", "storage_required phải là boolean."); }
            case PLAY_AUDIO -> { oneOf(n, "mode", Set.of("WONDERECHO_PRESET","TTS","SIREN")); if ("TTS".equalsIgnoreCase(n.get("mode").asText())) stringMax(n, "content", 500); }
            case LOG_EVENT -> { required(n,"event_type"); required(n,"severity"); required(n,"description"); }
            case PUSH_ALERT -> { required(n,"alert_type"); required(n,"severity"); required(n,"message"); }
            case CHECK_IF -> { required(n,"left_operand"); oneOf(n,"operator",Set.of("EQ","NE","GT","GTE","LT","LTE","IN","NOT_IN")); if (!n.has("right_operand")) throw error("WORKFLOW_PARAMS_INVALID", "Thiếu tham số right_operand."); required(n,"on_true"); required(n,"on_false"); }
            case WAIT -> positive(n,"duration_seconds",3600);
            case RECEIVE_COMMAND -> oneOf(n,"input_type",Set.of("TEXT","VOICE"));
        }
        if (n.has("timeout_seconds")) positive(n,"timeout_seconds",86400);
        return n;
    }
    private void required(JsonNode n,String key) { if (!n.hasNonNull(key) || n.get(key).asText().isBlank()) throw error("WORKFLOW_PARAMS_INVALID", "Thiếu tham số " + key + "."); }
    private void oneOf(JsonNode n,String key,Set<String> allowed) { required(n,key); if (!allowed.contains(n.get(key).asText().toUpperCase(Locale.ROOT))) throw error("WORKFLOW_PARAMS_INVALID", "Giá trị " + key + " không hợp lệ."); }
    private void arrayNonEmpty(JsonNode n,String key) { if (!n.has(key) || !n.get(key).isArray() || n.get(key).isEmpty()) throw error("WORKFLOW_PARAMS_INVALID", ""+key+" phải là mảng không rỗng."); }
    private void arrayAllowed(JsonNode n,String key,Set<String> allowed) { arrayNonEmpty(n,key); for (var value:n.get(key)) { if (!value.isTextual() || !allowed.contains(value.asText().toUpperCase(Locale.ROOT))) throw error("WORKFLOW_PARAMS_INVALID", "Giá trị "+key+" không hợp lệ."); } }
    private void numberRange(JsonNode n,String key,double min,double max) { if (!n.has(key) || !n.get(key).isNumber() || n.get(key).asDouble()<min || n.get(key).asDouble()>max) throw error("WORKFLOW_PARAMS_INVALID", key+" phải trong khoảng "+min+".."+max+"."); }
    private void optionalNumberRange(JsonNode n,String key,double min,double max) { if (n.has(key)) numberRange(n,key,min,max); }
    private void stringMax(JsonNode n,String key,int max) { required(n,key); if (!n.get(key).isTextual() || n.get(key).asText().length()>max) throw error("WORKFLOW_PARAMS_INVALID", key+" vượt quá "+max+" ký tự."); }
    private void positive(JsonNode n,String key,int max) { if (!n.has(key) || !n.get(key).canConvertToInt() || n.get(key).asInt()<=0 || n.get(key).asInt()>max) throw error("WORKFLOW_PARAMS_INVALID", key+" phải trong khoảng 1.."+max+"."); }
    private ApiException error(String code,String message) { return new ApiException(HttpStatus.BAD_REQUEST,code,message); }
}
