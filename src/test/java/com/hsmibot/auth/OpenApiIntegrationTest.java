package com.hsmibot.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OpenApiIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;

    @Test void scheduleDocsDescribeTheEstimateAndConflictEnvelope() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
            .andExpect(jsonPath("$.paths['/api/houses/{houseId}/schedules/duration-estimate'].get.security[0].bearerAuth").exists())
            .andExpect(jsonPath("$.components.schemas.ScheduleDurationEstimate.properties.reservationSeconds").exists())
            .andExpect(jsonPath("$.components.schemas.ScheduleWrite.properties.busyDelaySeconds.maximum").value(300))
            .andExpect(jsonPath("$.paths['/api/houses/{houseId}/schedules'].post.responses['409'].content['application/json'].examples.conflict.value.fieldErrors.suggestedStartAt").exists())
            .andExpect(jsonPath("$.paths['/api/houses/{houseId}/schedules/{scheduleId}/history/page'].get.security[0].bearerAuth").exists());
        mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }

    @Test void docsArePublicAndDescribeBearerAndWebRefreshWhileAccountRemainsProtected() throws Exception {
        mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk())
            .andExpect(jsonPath("$.withCredentials").value(true));
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
            .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
            .andExpect(jsonPath("$.paths['/api/auth/login'].post.security").isEmpty())
            .andExpect(jsonPath("$.paths['/api/auth/login'].post.parameters[0].name").value("X-Client-Type"))
            .andExpect(jsonPath("$.paths['/api/auth/refresh'].post.requestBody.content['application/json'].examples.web.value").isEmpty())
            .andExpect(jsonPath("$.paths['/api/auth/register'].post.responses['201']").exists())
            .andExpect(jsonPath("$.paths['/api/accounts/me'].get").exists());
        mvc.perform(get("/api/accounts/me")).andExpect(status().isUnauthorized());
    }

    @Test void mqttTransportChangesHaveExplicitHttpContracts() throws Exception {
        var result=mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var paths=json.readTree(result.getResponse().getContentAsString()).path("paths");
        var create=paths.path("/api/houses/{houseId}/missions").path("post");
        assertThat(create.path("responses").has("201")).isTrue();
        assertThat(create.path("security").toString()).contains("bearerAuth");
        assertThat(paths.has("/api/workflows/{workflowId}/runs")).isFalse();
        assertThat(paths.has("/api/workflow-library")).isFalse();
        assertThat(paths.has("/api/missions/{missionId}/execution")).isTrue();

    }

    @Test void captureUploadHasAnEnvelopeAndExplicitGatewayContract() throws Exception {
        var api=json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var operation=api.path("paths").path("/api/gateway/robots/{robotId}/media/{mediaId}/upload").path("post");
        assertThat(operation.path("operationId").asText()).isEqualTo("uploadRobotMedia");
        assertThat(operation.has("description")).isFalse();assertThat(operation.path("security").isEmpty()).isTrue();
        for(var code:java.util.List.of("200","400","401","403","404","413","415","502"))assertThat(operation.path("responses").has(code)).as(code).isTrue();
        var ref=operation.path("responses").path("200").path("content").path("application/json").path("schema").path("$ref").asText();
        assertThat(api.path("components").path("schemas").path(ref.substring(ref.lastIndexOf('/')+1)).path("properties").has("data")).isTrue();
        for(var parameter:operation.path("parameters")){
            assertThat(parameter.path("description").asText()).isNotBlank();
            assertThat(parameter.path("required").asBoolean()).isTrue();
        }
        mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());
    }

    @Test void eachOperationHasConciseSummaryTypedSchemasExamplesAndExplicitSecurity() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var api = json.readTree(result.getResponse().getContentAsString());
        assertThat(api.path("info").path("title").asText()).isEqualTo("HSMIBot Backend API");
        for (var entry : api.path("paths").properties()) {
            for (var method : entry.getValue().properties()) {
                var operation = method.getValue();
                assertThat(operation.path("operationId").asText()).isNotBlank();
                assertThat(operation.path("summary").asText()).isNotBlank();
                assertThat(operation.path("tags").isEmpty()).isFalse();
                boolean publicEndpoint = java.util.Set.of("/api/auth/register", "/api/auth/login",
                    "/api/auth/refresh", "/api/auth/logout", "/api/auth/google", "/api/auth/email/otp/request", "/api/auth/email/verify",
                    "/api/auth/email/password/request", "/api/auth/email/password/reset",
                    "/api/accounts/avatars/{fileKey}").contains(entry.getKey());
                boolean gatewayEndpoint = entry.getKey().startsWith("/api/gateway/");
                if (gatewayEndpoint && (entry.getKey().contains("/configuration-sync/") || entry.getKey().contains("/mapping/")))
                    assertThat(operation.path("security").get(0).has("robotGatewayKey")).isTrue();
                else if (gatewayEndpoint) assertThat(operation.path("security").isEmpty()).isTrue();
                if (publicEndpoint) assertThat(operation.path("security").isEmpty()).isTrue();
                else if (!gatewayEndpoint) assertThat(operation.path("security").get(0).has("bearerAuth")).isTrue();
                for (var response : operation.path("responses").properties()) {
                    if (response.getKey().equals("204") && response.getValue().path("content").isEmpty()) continue;
                    // 304 Not Modified carries no body by definition, whatever springdoc infers.
                    if (response.getKey().equals("304")) continue;
                    if (response.getKey().startsWith("2") && !response.getValue().path("content").has("application/json")) {
                        var content = response.getValue().path("content");
                        assertThat(content.isEmpty()).isFalse();
                        for (var binary : content.properties()) {
                            if (binary.getKey().equals("text/event-stream")) {
                                assertThat(binary.getValue().path("schema").path("type").asText()).isEqualTo("string");
                            } else {
                                assertThat(java.util.Set.of("image/jpeg","image/png","application/zip","application/octet-stream","multipart/x-mixed-replace")).contains(binary.getKey());
                                assertThat(binary.getValue().path("schema").path("format").asText()).isEqualTo("binary");
                            }
                        }
                        continue;
                    }
                    var media = response.getValue().path("content").path("application/json");
                    assertThat(media.has("schema")).as(entry.getKey() + " " + response.getKey() + " schema").isTrue();
                    assertThat(media.has("examples") || media.has("example"))
                        .as(entry.getKey() + " " + response.getKey() + " examples").isTrue();
                    var values = new java.util.ArrayList<tools.jackson.databind.JsonNode>();
                    if (media.has("example")) values.add(media.path("example"));
                    for (var example : media.path("examples").properties()) values.add(example.getValue().path("value"));
                    for (var value : values) {
                        if (response.getKey().startsWith("2")) {
                            boolean rawMissionPage = java.util.Set.of("listMissions", "listMissionHistory", "listMissionEvents", "listMissionExecutionHistory")
                                .contains(operation.path("operationId").asText());
                            boolean rawDownloadUrl = "createPrivateMediaDownloadUrl".equals(operation.path("operationId").asText());
                            boolean rawConfig = "downloadRobotConfigurationSnapshot".equals(operation.path("operationId").asText());
                            boolean rawMarkedCount = "markAllAlertsRead".equals(operation.path("operationId").asText());
                            assertThat(value.has(rawConfig ? "configuration" : rawMissionPage ? "content" : rawDownloadUrl ? "url" : rawMarkedCount ? "markedCount" : "data")).isTrue();
                        }
                        else {
                            assertThat(value.has("code")).isTrue();
                            assertThat(value.has("message")).isTrue();
                            assertThat(value.has("fieldErrors")).isTrue();
                        }
                    }
                }
                for (var parameter : operation.path("parameters")) {
                    assertThat(parameter.path("name").asText()).isNotEqualTo("jwt");
                }
            }
        }
        var schemas = api.path("components").path("schemas");
        assertThat(schemas.path("RegisterRequest").path("required").toString()).contains("email", "password", "fullName");
        assertThat(schemas.path("RegisterRequest").path("properties").path("password").path("writeOnly").asBoolean()).isTrue();
        assertThat(schemas.path("AccountProfile").path("properties").has("role")).isFalse();
        assertThat(schemas.path("AccountProfile").path("properties").has("emailVerified")).isTrue();
        assertThat(schemas.path("VerifyEmailRequest").path("properties").path("otp").path("type").asText()).isEqualTo("string");
        assertThat(schemas.path("VerifyEmailRequest").path("properties").path("otp").path("writeOnly").asBoolean()).isTrue();
        assertThat(api.path("paths").path("/api/auth/google").path("post").path("responses").has("202")).isFalse();
        assertThat(schemas.path("AccountProfile").path("properties").path("status").path("enum").toString())
            .contains("ACTIVE", "INACTIVE", "PENDING_VERIFICATION").doesNotContain("SUSPENDED");
        assertThat(api.path("paths").path("/api/auth/google").path("post").path("responses").has("409")).isTrue();
        assertThat(schemas.path("ApiError").path("properties").has("fieldErrors")).isTrue();
        mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());
    }
    @Test void missionContractUsesTypedResponsesAndHidesInternalIdentityParameters() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var api = json.readTree(result.getResponse().getContentAsString());
        var mission = api.path("paths").path("/api/missions/{missionId}").path("get");
        assertThat(mission.path("responses").path("200").path("content").path("application/json")
            .path("schema").path("$ref").asText()).endsWith("/ViewResponse");
        for (var entry : api.path("paths").properties()) {
            if (!entry.getKey().contains("/missions") && !entry.getKey().endsWith("/mission-events")) continue;
            for (var operation : entry.getValue().properties()) {
                assertThat(operation.getValue().has("description")).isFalse();
                for (var parameter : operation.getValue().path("parameters")) {
                    assertThat(parameter.path("name").asText()).isNotIn("p", "principal", "header", "X-Account-Id");
                }
            }
        }
        mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());
    }
}
