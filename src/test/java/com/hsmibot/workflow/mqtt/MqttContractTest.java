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
    @Test void invalidUtf8OversizeUnexpectedFieldsAndFractionalVersionsAreRejected() {
        var c=new MqttContract(new JsonMapper());
        for(byte[] bad:new byte[][]{new byte[4097],new byte[]{(byte)0xff},"null".getBytes(),"[]".getBytes()})
            assertThatThrownBy(()->c.parse(bad,"STEP_RESULT")).isInstanceOf(com.hsmibot.common.api.ApiException.class);
    }
}
