package com.hsmibot.workflow.mqtt;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.mock;

/**
 * deploy/verify-backend-mqtt.sh treats "MQTT command subscriptions granted" as proof of an MQTT session.
 * The real Paho adapter against the loopback MQTT 5/TLS fixture must log it only after the broker's SUBACK
 * grants QoS 1, never on CONNACK alone or on a denied SUBACK.
 */
class PahoMqttWireSubscriptionLogTest {
    static final String GRANTED="MQTT command subscriptions granted";
    @TempDir Path directory;
    Mqtt5TlsFixture broker;
    PahoMqttWire wire;
    final ListAppender<ILoggingEvent> logs=new ListAppender<>();
    final Logger logger=(Logger)LoggerFactory.getLogger(PahoMqttWire.class);
    Level previousLevel;

    @BeforeEach void start() throws Exception {
        broker=new Mqtt5TlsFixture(directory);
        // Other suites' Spring contexts leave the test profile's root WARN behind; production logs INFO here.
        previousLevel=logger.getLevel();logger.setLevel(Level.INFO);
        logs.start();logger.addAppender(logs);
    }
    @AfterEach void stop() throws Exception {
        logger.detachAppender(logs);logger.setLevel(previousLevel);
        if(wire!=null)wire.close();
        broker.close();
    }
    PahoMqttWire wire() throws Exception {
        var settings=new MqttSettings();
        settings.setEnabled(true);settings.setRobotDatabaseId(7L);settings.setUsername("backend-test");settings.setPassword("test-only");
        settings.setUri(broker.uri());settings.setRetrySeconds(1);
        return new PahoMqttWire(settings,mock(MqttInbound.class),broker.clientSockets());
    }
    List<String> messages(){return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();}
    void await(BooleanSupplier condition) throws InterruptedException {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while(!condition.getAsBoolean()){if(System.nanoTime()>deadline)fail("condition not reached: "+broker.trace+" "+messages());Thread.sleep(20);}
    }

    @Test void grantedIsLoggedOnlyAfterTheBrokerSubackGrantsQos1() throws Exception {
        var gate=new CountDownLatch(1);broker.subackGate=gate;
        wire=wire();
        await(()->{wire.ready();return broker.trace.contains("subscribe");});
        // Connected (CONNACK) and SUBSCRIBE sent, SUBACK still held by the broker.
        Thread.sleep(300);
        assertThat(messages()).doesNotContain(GRANTED);
        assertThat(wire.ready()).isFalse();
        gate.countDown();
        await(()->messages().contains(GRANTED));
        assertThat(broker.trace.indexOf("suback")).isGreaterThan(broker.trace.indexOf("subscribe"));
        assertThat(wire.ready()).isTrue();
        assertThat(messages().stream().filter(GRANTED::equals)).hasSize(1);
    }

    @Test void aDeniedSubackNeverLogsGranted() throws Exception {
        broker.subackReasonCode=0x87;
        wire=wire();
        await(()->{wire.ready();return broker.trace.contains("suback")&&messages().stream().anyMatch(m->m.startsWith("MQTT subscription denied"));});
        assertThat(messages()).doesNotContain(GRANTED);
        assertThat(wire.ready()).isFalse();
    }
}
