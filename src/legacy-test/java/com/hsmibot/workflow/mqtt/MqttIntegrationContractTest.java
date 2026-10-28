package com.hsmibot.workflow.mqtt;

import com.hsmibot.robot.entity.Robot;
import com.hsmibot.workflow.entity.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.LoaderOptions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class MqttIntegrationContractTest {
    private final JsonMapper json=new JsonMapper();
    private final MqttContract contract=new MqttContract(json);
    private GatewayCommand command() {
        var robot=new Robot();robot.setRobotId(7L);
        var run=new WorkflowRun();run.setRunId(201L);run.setRobot(robot);
        var task=new TaskRun();task.setWorkflowRun(run);
        var step=new StepRun();step.setStepRunId(301L);step.setTaskRun(task);
        var c=new GatewayCommand();c.setCommandId(101L);c.setStepRun(step);c.setRobot(robot);c.setExpiresAt(LocalDateTime.of(2026,11,1,0,5));return c;
    }
    private String receipt() {return "{\"schemaVersion\":1,\"type\":\"COMMAND_ACK\",\"robotId\":\"hsmibot\",\"commandId\":101,\"workflowRunId\":201,\"stepRunId\":301,\"status\":\"RECEIVED\"}";}
    private String success() {return receipt().replace("COMMAND_ACK","STEP_RESULT").replace("\"RECEIVED\"","\"SUCCEEDED\",\"output\":{\"duration_seconds\":1},\"error\":null");}
    private String failure() {return success().replace("SUCCEEDED","FAILED").replace("\"output\":{\"duration_seconds\":1},\"error\":null","\"output\":null,\"error\":\"Wait failed\"");}
    private JsonNode parse(String data,String type){return contract.parse(data.getBytes(StandardCharsets.UTF_8),type);}

    @Test void generatedCommandsReceiptsResultsAndDurableAcksMatchCanonicalFieldSetsAndConstants() throws Exception {
        var schema=json.readTree(Files.readString(Path.of("docs/mqtt-v1.schema.json")));
        assertThat(schema.path("oneOf").size()).isEqualTo(5);
        for(var message:List.of(json.readTree(contract.command(command())),parse(receipt(),"COMMAND_ACK"),parse(success(),"STEP_RESULT"),parse(failure(),"STEP_RESULT"),json.readTree(contract.resultAck(command())))) {
            JsonNode variant=null;
            for(var candidate:schema.path("oneOf")) {
                var props=candidate.path("properties");
                if(props.path("type").path("const").equals(message.path("type"))
                        && (!props.has("status")||props.path("status").path("const").equals(message.path("status")))) variant=candidate;
            }
            assertThat(variant).isNotNull();var props=variant.path("properties");
            assertThat(message.propertyNames()).isEqualTo(props.propertyNames());
            assertThat(variant.path("additionalProperties").asBoolean()).isFalse();
            assertThat(variant.path("required").size()).isEqualTo(message.size());
            for(var field:props.properties())if(field.getValue().has("const"))assertThat(message.path(field.getKey())).isEqualTo(field.getValue().path("const"));
        }
        var outbound=json.readTree(contract.command(command()));
        assertThat(outbound.path("input").toString()).isEqualTo("{\"duration_seconds\":1}");
        assertThat(Instant.parse(outbound.path("expiresAt").asText())).isEqualTo(command().getExpiresAt().atZone(ZoneId.systemDefault()).toInstant());
        assertThat(outbound.path("commandId").asLong()).isEqualTo(101);assertThat(outbound.path("workflowRunId").asLong()).isEqualTo(201);assertThat(outbound.path("stepRunId").asLong()).isEqualTo(301);
    }
    @Test void nonOneSecondResultsCoercionsAndUnknownFieldsAreRejected() {
        for(String value:List.of("0","2","-1","1.0","\"1\"","null","4294967297"))
            assertThatThrownBy(()->parse(success().replace("\"duration_seconds\":1","\"duration_seconds\":"+value),"STEP_RESULT")).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        for(String bad:List.of(receipt().replace("hsmibot","other"),receipt().replace("\"commandId\":101","\"commandId\":0"),
                receipt().replace("\"commandId\":101","\"commandId\":9223372036854775808"),receipt().replace("\"schemaVersion\":1","\"schemaVersion\":1.0"),
                receipt().replace("\"schemaVersion\":1","\"schemaVersion\":4294967297"),receipt().replace("\"RECEIVED\"","\"SUCCEEDED\""),receipt().replace("\"status\"","\"extra\":true,\"status\"")))
            assertThatThrownBy(()->parse(bad,"COMMAND_ACK")).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        assertThatThrownBy(()->parse(failure().replace("Wait failed"," "),"STEP_RESULT")).isInstanceOf(com.hsmibot.common.api.ApiException.class);
    }
    @Test void everyLaptopConnectionSettingCanBindExternallyAndDefaultTopicsStayExact() {
        var defaults=new MqttSettings();assertThat(defaults.isEnabled()).isFalse();
        assertThat(List.of(defaults.commands(),defaults.commandAcks(),defaults.results(),defaults.resultAcks())).containsExactly(
                "hsmibot/v1/robots/hsmibot/commands","hsmibot/v1/robots/hsmibot/command-acks","hsmibot/v1/robots/hsmibot/step-results","hsmibot/v1/robots/hsmibot/result-acks");
        var source=new MapConfigurationPropertySource(Map.of("app.robot.mqtt.enabled","true","app.robot.mqtt.robot-database-id","7",
                "app.robot.mqtt.uri","ssl://broker.example.com:8883","app.robot.mqtt.username","backend-test","app.robot.mqtt.password","test-only",
                "app.robot.mqtt.client-id","laptop-test","app.robot.mqtt.topic-prefix","test/v1/hsmibot","app.robot.mqtt.retry-seconds","9"));
        var configured=new Binder(source).bind("app.robot.mqtt",MqttSettings.class).orElseThrow(NoSuchElementException::new);configured.validate();
        assertThat(configured.getUri()).isEqualTo("ssl://broker.example.com:8883");assertThat(configured.getClientId()).isEqualTo("laptop-test");
        assertThat(configured.getRobotDatabaseId()).isEqualTo(7);assertThat(configured.getRetrySeconds()).isEqualTo(9);
        assertThat(configured.commands()).isEqualTo("test/v1/hsmibot/commands");
    }
    @Test void brokerAclHasOnlyTwoAuthenticatedPrincipalsAndEightInverseExactGrants() throws Exception {
        var settings=new MqttSettings();Map<String,Set<String>> grants=new LinkedHashMap<>();String user=null;
        for(String line:Files.readAllLines(Path.of("deploy/mqtt/acl.example"))) {
            if(line.isBlank()||line.startsWith("#"))continue;
            if(line.startsWith("user ")){user=line.substring(5);grants.put(user,new HashSet<>());}
            else{assertThat(user).isNotNull();assertThat(line).doesNotContain("+","#","%c","%u");grants.get(user).add(line);}
        }
        assertThat(grants.keySet()).containsExactly("hsmibot-backend-active","hsmibot-robot");
        assertThat(grants.get("hsmibot-backend-active")).containsExactlyInAnyOrder("topic write "+settings.commands(),"topic read "+settings.commandAcks(),"topic read "+settings.results(),"topic write "+settings.resultAcks());
        assertThat(grants.get("hsmibot-robot")).containsExactlyInAnyOrder("topic read "+settings.commands(),"topic write "+settings.commandAcks(),"topic write "+settings.results(),"topic read "+settings.resultAcks());
        var config=Files.readString(Path.of("deploy/mqtt/mosquitto.conf.example"));
        assertThat(config).contains("allow_anonymous false","use_username_as_clientid true","retain_available false","listener 8883","max_qos 1","certfile ","keyfile ","password_file ","acl_file ");
        assertThat(config).doesNotContain("listener 1883","pattern ");
    }
    @Test @SuppressWarnings("unchecked") void brokerTemplateRunsNonprivilegedAndNeedsExternalFilesAndApprovedImage() throws Exception {
        Map<String,Object> compose=new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(Path.of("deploy/mqtt/compose.example.yaml")));
        var services=(Map<String,Object>)compose.get("services");var broker=(Map<String,Object>)services.get("mqtt");
        assertThat(broker.get("user")).isEqualTo("1883:1883");assertThat(broker.get("privileged")).isEqualTo(false);
        assertThat(broker.get("read_only")).isEqualTo(true);assertThat(broker.get("cap_drop")).isEqualTo(List.of("ALL"));
        assertThat(broker.get("security_opt")).isEqualTo(List.of("no-new-privileges:true"));
        assertThat(broker.get("image").toString()).startsWith("${MOSQUITTO_IMAGE:?");
        assertThat(broker.get("ports").toString()).contains(":8883:8883").doesNotContain(":1883:");
        assertThat(broker).doesNotContainKeys("network_mode","devices");assertThat(broker.toString()).doesNotContain("docker.sock");
    }
}
