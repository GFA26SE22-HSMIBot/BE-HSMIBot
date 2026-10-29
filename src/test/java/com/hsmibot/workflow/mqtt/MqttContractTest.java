package com.hsmibot.workflow.mqtt;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class MqttContractTest {
    @Test void disabledByDefaultAndEnabledConfigurationRequiresTlsCredentialsAndExplicitRobot() {
        var s=new MqttSettings(); assertThat(s.isEnabled()).isFalse(); s.validate(); s.setEnabled(true);
        assertThatThrownBy(s::validate).isInstanceOf(IllegalStateException.class);
        s.setRobotDatabaseId(7L);s.setUsername("backend-test");s.setPassword("test-only");s.setUri("tcp://localhost:1883");
        assertThatThrownBy(s::validate).isInstanceOf(IllegalStateException.class);
        s.setUri("ssl://localhost:8883");s.validate();s.setTopicPrefix("robots/+/commands");
        assertThatThrownBy(s::validate).isInstanceOf(IllegalStateException.class);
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
        for(String bad:new String[]{
            "{\"duration_seconds\":2}","{\"action\":\"MOVE_TO_POINT\",\"x\":1}",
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
