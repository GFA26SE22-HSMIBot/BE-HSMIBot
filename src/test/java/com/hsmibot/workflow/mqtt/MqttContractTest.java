package com.hsmibot.workflow.mqtt;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class MqttContractTest {
    @Test void acceptsOnlyACompleteTenBitFilteredAdcPair() {
        var contract = new MqttContract(new JsonMapper());
        String packet = """
                {"schemaVersion":2,"type":"TELEMETRY","robotId":"hsmibot",
                "bootId":"00000000000000000000000000000001","sequence":1,"sentAt":"2026-12-20T08:00:00Z",
                "pose":null,"batteryMillivolts":null,"navigation":null,"environment":{"ageMs":0,"mq2RawAdc":310,"mq135RawAdc":330,
                "mq2Adc":300,"mq135Adc":320,"temperatureC":null,"humidityPct":null}}
                """;
        assertThat(contract.telemetry(packet.getBytes()).path("environment").path("mq2Adc").asInt()).isEqualTo(300);
        assertThat(contract.telemetry(packet.replace("300", "null").getBytes())
                .path("environment").path("mq2Adc").isNull()).isTrue();
        for (String invalid : new String[]{packet.replace("300", "1024"), packet.replace("\"mq135Adc\":320,", "")}) {
            assertThatThrownBy(() -> contract.telemetry(invalid.getBytes()))
                    .isInstanceOf(com.hsmibot.common.api.ApiException.class);
        }
    }

    @Test void disabledByDefaultAndEnabledConfigurationRequiresTlsCredentialsAndExplicitRobot() {
        var s=new MqttSettings(); assertThat(s.isEnabled()).isFalse(); s.validate(); s.setEnabled(true);
        assertThatThrownBy(s::validate).isInstanceOf(IllegalStateException.class);
        s.setRobotDatabaseId(7L);s.setUsername("backend-test");s.setPassword("test-only");s.setUri("tcp://localhost:1883");
        assertThatThrownBy(s::validate).isInstanceOf(IllegalStateException.class);
        s.setUri("ssl://localhost:8883");s.validate();s.setTopicPrefix("robots/+/commands");
        assertThatThrownBy(s::validate).isInstanceOf(IllegalStateException.class);
    }
    @Test void navigationNeedsOnlyItsSwitchAndNoExpiringAuthorityWindow() {
        var s=new MqttSettings();
        s.setEnabled(true);s.setRobotDatabaseId(7L);s.setUsername("backend-test");s.setPassword("test-only");
        s.setUri("ssl://localhost:8883");
        assertThat(s.navigationAuthorized()).isFalse();
        s.setNavigationEnabled(true);
        s.validate(); // no deadline to supply, so an enabled deployment is valid as it stands
        assertThat(s.navigationAuthorized()).isTrue();
        s.setEnabled(false);
        assertThat(s.navigationAuthorized()).isFalse();
    }
    @Test void mqtt5OptionsKeepTlsHostnameVerificationAndDurableBrokerSession() {
        var o=PahoMqttWire.options(new MqttSettings());
        assertThat(o.getMqttVersion()).isEqualTo(5);
        assertThat(o.isHttpsHostnameVerificationEnabled()).isTrue();
        assertThat(o.isCleanStart()).isFalse();assertThat(o.getSessionExpiryInterval()).isEqualTo(86400);
        assertThat(o.getSocketFactory()).isInstanceOf(javax.net.ssl.SSLSocketFactory.class);
    }
    @Test void successOutputsMatchExactlyOneActionShape() {
        var json=new JsonMapper();
        assertThat(MqttContract.successAction(json.readTree("{\"duration_seconds\":1}"))).isEqualTo("WAIT");
        assertThat(MqttContract.successAction(json.readTree("{\"action\":\"MOVE_TO_POINT\"}"))).isEqualTo("MOVE_TO_POINT");
        assertThat(MqttContract.successAction(json.readTree("{\"action\":\"READ_ENVIRONMENT\",\"sensors\":[\"SMOKE\"],\"sample_count\":3,\"smoke\":410,\"temperature\":null,\"humidity\":55.5,\"air_quality_raw\":230}"))).isEqualTo("READ_ENVIRONMENT");
        assertThat(MqttContract.successAction(json.readTree("{\"action\":\"ANALYZE_VISION\",\"mode\":\"MOTION\",\"detected\":null,\"count\":null,\"max_confidence\":null,\"recognition_status\":null,\"person_id\":null,\"unknown_person\":null}"))).isEqualTo("ANALYZE_VISION");
        assertThat(MqttContract.successAction(json.readTree("{\"action\":\"PLAY_AUDIO\",\"mode\":\"TTS\",\"backend\":\"ESPEAK_NG_ALSA\"}"))).isEqualTo("PLAY_AUDIO");
        var snapshot="{\"action\":\"CAPTURE_MEDIA\",\"mode\":\"SNAPSHOT\",\"media_id\":7,\"mime_type\":\"image/jpeg\",\"size_bytes\":48211,\"duration_seconds\":null,\"upload_status\":\"AVAILABLE\"}";
        var video="{\"action\":\"CAPTURE_MEDIA\",\"mode\":\"VIDEO\",\"media_id\":7,\"mime_type\":\"video/mp4\",\"size_bytes\":1048576,\"duration_seconds\":5.02,\"upload_status\":\"AVAILABLE\"}";
        assertThat(MqttContract.successAction(json.readTree(snapshot))).isEqualTo("CAPTURE_MEDIA");
        assertThat(MqttContract.successAction(json.readTree(video))).isEqualTo("CAPTURE_MEDIA");
        for(String bad:new String[]{snapshot.replace("image/jpeg","video/mp4"),snapshot.replace("null","1.0"),video.replace("5.02","null"),
            video.replace("video/mp4","image/jpeg"),snapshot.replace("AVAILABLE","PENDING"),snapshot.replace("48211","26214401"),
            snapshot.replace("\"media_id\":7","\"media_id\":0"),snapshot.replace("SNAPSHOT","STREAM"),snapshot.replace("}",",\"file_path\":\"/x\"}")})
            assertThat(MqttContract.successAction(json.readTree(bad))).as(bad).isNull();
        for(String bad:new String[]{
            "{\"duration_seconds\":0}","{\"duration_seconds\":3601}","{\"duration_seconds\":1.5}","{\"action\":\"MOVE_TO_POINT\",\"x\":1}",
            "{\"action\":\"READ_ENVIRONMENT\",\"sensors\":[\"SMOKE\",\"SMOKE\"],\"sample_count\":3,\"smoke\":1,\"temperature\":null,\"humidity\":null,\"air_quality_raw\":null}",
            "{\"action\":\"READ_ENVIRONMENT\",\"sensors\":[\"SMOKE\"],\"sample_count\":3,\"smoke\":1.5,\"temperature\":null,\"humidity\":null,\"air_quality_raw\":null}",
            "{\"action\":\"READ_ENVIRONMENT\",\"sensors\":[\"SMOKE\"],\"sample_count\":3,\"smoke\":1}",
            "{\"action\":\"ANALYZE_VISION\",\"mode\":\"MOTION\",\"detected\":\"yes\",\"count\":null,\"max_confidence\":null,\"recognition_status\":null,\"person_id\":null,\"unknown_person\":null}",
            "{\"action\":\"ANALYZE_VISION\",\"mode\":\"MOTION\",\"detected\":null,\"count\":null,\"max_confidence\":1.5,\"recognition_status\":null,\"person_id\":null,\"unknown_person\":null}",
            "{\"action\":\"ANALYZE_VISION\",\"mode\":\"FACE_RECOGNITION\",\"detected\":true,\"count\":1,\"max_confidence\":null,\"recognition_status\":\"MAYBE\",\"person_id\":null,\"unknown_person\":false}",
            "{\"action\":\"PLAY_AUDIO\",\"mode\":\"SIREN\",\"backend\":\"ESPEAK_NG_ALSA\"}","{\"action\":\"CAPTURE_MEDIA\"}","[]"})
            assertThat(MqttContract.successAction(json.readTree(bad))).as(bad).isNull();
    }
    @Test void invalidUtf8OversizeUnexpectedFieldsAndFractionalVersionsAreRejected() {
        var c=new MqttContract(new JsonMapper());
        for(byte[] bad:new byte[][]{new byte[4097],new byte[]{(byte)0xff},"null".getBytes(),"[]".getBytes()})
            assertThatThrownBy(()->c.parse(bad,"STEP_RESULT")).isInstanceOf(com.hsmibot.common.api.ApiException.class);
    }
}
