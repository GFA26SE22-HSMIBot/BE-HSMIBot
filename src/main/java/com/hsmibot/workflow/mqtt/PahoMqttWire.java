package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import jakarta.annotation.PreDestroy;
import org.eclipse.paho.mqttv5.client.*;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.*;
import org.eclipse.paho.mqttv5.common.packet.MqttProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
@ConditionalOnProperty(name="app.robot.mqtt.enabled",havingValue="true")
public class PahoMqttWire implements MqttWire, MqttCallback, AutoCloseable {
    private static final Logger log=LoggerFactory.getLogger(PahoMqttWire.class);
    private volatile MqttAsyncClient client;
    private final MqttConnectionOptions options;
    private final MqttSettings settings;
    private final MqttInbound inbound;
    private volatile boolean subscribed;
    private boolean attempted;
    private long nextConnectNanos;
    private volatile boolean connecting;
    /** QoS 1 Mission work leaves the Paho callback immediately so a slow result cannot starve keepalive. */
    private final ExecutorService inboundExecutor=Executors.newSingleThreadExecutor(task->{
        var thread=new Thread(task,"mqtt-inbound"); thread.setDaemon(true); return thread;
    });
    /** Telemetry never mutates Mission state; keep it off the execution inbound thread. */
    private final ExecutorService telemetryExecutor=Executors.newSingleThreadExecutor(task->{
        var thread=new Thread(task,"mqtt-telemetry"); thread.setDaemon(true); return thread;
    });
    /** One STEP_RESULT per commandId on mqtt-inbound; further copies are PUBACK'd until the in-flight finishes. */
    private final ConcurrentHashMap.KeySetView<Long,Boolean> inFlightResults=ConcurrentHashMap.newKeySet();

    @org.springframework.beans.factory.annotation.Autowired
    public PahoMqttWire(MqttSettings settings,MqttInbound inbound) throws MqttException {
        this(settings,inbound,(javax.net.ssl.SSLSocketFactory)javax.net.ssl.SSLSocketFactory.getDefault());
    }
    PahoMqttWire(MqttSettings settings,MqttInbound inbound,javax.net.ssl.SSLSocketFactory sockets) throws MqttException {
        settings.validate(); this.settings=settings; this.inbound=inbound;
        options=options(settings); options.setSocketFactory(sockets); client=newClient();
    }
    static MqttConnectionOptions options(MqttSettings s) {
        var o=new MqttConnectionOptions();
        o.setUserName(s.getUsername()); o.setPassword(s.getPassword().getBytes(StandardCharsets.UTF_8));
        o.setCleanStart(false); o.setSessionExpiryInterval(86400L); o.setAutomaticReconnect(false);
        o.setConnectionTimeout(5); o.setKeepAliveInterval(20); o.setHttpsHostnameVerificationEnabled(true);
        o.setMaximumPacketSize(8192L); o.setReceiveMaximum(10);
        // JSSE default trust/key stores support private CAs and optional mTLS without disabling verification.
        o.setSocketFactory(javax.net.ssl.SSLSocketFactory.getDefault());
        return o;
    }
    private MqttAsyncClient newClient() throws MqttException {
        var fresh=new MqttAsyncClient(settings.getUri(),settings.getClientId(),new MemoryPersistence());
        fresh.setCallback(this); fresh.setManualAcks(true); return fresh;
    }
    @Override public synchronized boolean ready() {
        if (client.isConnected()) return subscribed;
        subscribed=false;
        if (connecting || System.nanoTime()<nextConnectNanos) return false;
        nextConnectNanos=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(settings.getRetrySeconds());
        try {
            // Recreate client state on reconnect. Broker session + DB outbox survive the connection;
            // no in-memory outbound queue is trusted for recovery or execution deduplication.
            if (attempted) { client.close(true); client=newClient(); }
            attempted=true; connecting=true;
            client.connect(options,null,new MqttActionListener() {
            @Override public void onSuccess(IMqttToken token) { connecting=false; }
            @Override public void onFailure(IMqttToken token,Throwable error) {
                connecting=false; String detail=connectFailure(error);
                log.warn("MQTT connect failed ({})",detail);
            }
        }); }
        catch (MqttException e) {
            connecting=false; String detail=connectFailure(e);
            log.warn("MQTT connect failed ({})",detail);
        }
        return false;
    }
    /** Class, broker reason code, message and root cause. No URI, username or password. */
    static String connectFailure(Throwable error) {
        if (error==null) return "unknown";
        var detail=new StringBuilder(error.getClass().getSimpleName());
        if (error instanceof MqttException mqtt && mqtt.getReasonCode()!=0)
            detail.append(" reason=").append(mqtt.getReasonCode());
        if (error.getMessage()!=null && !error.getMessage().isBlank())
            detail.append(": ").append(error.getMessage());
        Throwable root=error;
        while (root.getCause()!=null && root.getCause()!=root) root=root.getCause();
        if (root!=error) {
            detail.append("; cause ").append(root.getClass().getSimpleName());
            if (root.getMessage()!=null && !root.getMessage().isBlank())
                detail.append(": ").append(root.getMessage());
        }
        return detail.toString();
    }
    @Override public void publish(String topic,String payload,long expirySeconds) {
        if (!client.isConnected()) throw new IllegalStateException("MQTT disconnected");
        var msg=new MqttMessage(payload.getBytes(StandardCharsets.UTF_8)); msg.setQos(1); msg.setRetained(false);
        var properties=new MqttProperties(); properties.setContentType("application/json");
        properties.setPayloadFormat(true); properties.setMessageExpiryInterval(expirySeconds); msg.setProperties(properties);
        try { client.publish(topic,msg); } // no blocking waits on the Paho callback thread
        catch (MqttException e) { throw new IllegalStateException("MQTT publish deferred",e); }
    }
    @Override public void connectComplete(boolean reconnect,String uri) {
        connecting=false;
        try {
            var subscriptions=new MqttSubscription[]{new MqttSubscription(settings.commandAcks(),1),
                    new MqttSubscription(settings.results(),1),new MqttSubscription(settings.telemetry(),0),
                    new MqttSubscription(settings.teleopAcks(),1),new MqttSubscription(settings.operationAcks(),1)};
            for(var subscription:subscriptions) {subscription.setRetainAsPublished(true);subscription.setRetainHandling(2);}
            client.subscribe(subscriptions,null,new MqttActionListener() {
                @Override public void onSuccess(IMqttToken token) {
                    subscribed=commandSubscriptionsGranted(token.getGrantedQos());
                    if (!subscribed) { log.error("MQTT subscription denied or QoS 1 unavailable"); return; }
                    // deploy/verify-backend-mqtt.sh waits for this exact line after every deployment.
                    log.info("MQTT command subscriptions granted");
                    if (token.getGrantedQos()[2]>=0x80) log.warn("MQTT telemetry subscription denied; robot status unavailable");
                    if (!operationAcksGranted(token.getGrantedQos())) log.warn("MQTT operation-acks subscription denied; localization ACKs unavailable");
                }
                @Override public void onFailure(IMqttToken token,Throwable error) { subscribed=false; log.error("MQTT subscription failed"); }
            },null);
        } catch (MqttException e) { subscribed=false; log.error("MQTT subscription deferred"); }
    }
    /**
     * Command receipts/results and teleop ACKs require QoS 1; a denied telemetry or operation-acks
     * subscription only loses display/localization state and never blocks Mission navigation.
     */
    public static boolean commandSubscriptionsGranted(int[] granted) {
        return (granted.length==4 || granted.length==5) && granted[0]==1 && granted[1]==1 && granted[3]==1;
    }
    public static boolean operationAcksGranted(int[] granted) {
        return granted.length==5 && granted[4]==1;
    }
    @Override public void messageArrived(String topic,MqttMessage message) {
        byte[] payload=message.getPayload()==null?new byte[0]:Arrays.copyOf(message.getPayload(),message.getPayload().length);
        int id=message.getId(); int qos=message.getQos(); boolean retained=message.isRetained();
        if (settings.telemetry().equals(topic)) {
            telemetryExecutor.execute(()->deliver(topic,payload,retained,qos,id));
            return;
        }
        if (settings.results().equals(topic)) {
            try {
                if (inbound.acknowledgeCachedResult(payload,this)) {
                    complete(id,qos);
                    return;
                }
            } catch (ApiException e) {
                // Conflict or invalid: fall through to the durable inbound path for the authoritative response.
                log.warn("MQTT cached result rejected ({})",e.code());
            } catch (RuntimeException e) {
                log.warn("MQTT cached result failed ({})",e.getClass().getSimpleName());
            }
            Long commandId=inbound.resultCommandId(payload);
            if (commandId!=null && !inFlightResults.add(commandId)) {
                // Another copy is already on mqtt-inbound; PUBACK this duplicate without enqueuing.
                complete(id,qos);
                return;
            }
            inboundExecutor.execute(()->{
                try { deliver(topic,payload,retained,qos,id); }
                finally { if (commandId!=null) inFlightResults.remove(commandId); }
            });
            return;
        }
        inboundExecutor.execute(()->deliver(topic,payload,retained,qos,id));
    }
    private void deliver(String topic,byte[] payload,boolean retained,int qos,int id) {
        try { inbound.accept(topic,payload,retained,qos,this); }
        catch (ApiException e) {
            // Poison/unauthorized messages are discarded without an application result ACK.
            log.warn("MQTT message rejected ({})",e.code());
        }
        catch (RuntimeException e) {
            // No PUBACK. Drop the connection so the persistent session redelivers.
            log.warn("MQTT inbound failed ({})",e.getClass().getSimpleName());
            try { client.disconnectForcibly(0,0,false); } catch (MqttException ignored) { }
            return;
        }
        complete(id,qos);
    }
    private void complete(int id,int qos) {
        try { client.messageArrivedComplete(id,qos); }
        catch (MqttException e) { log.warn("MQTT ack deferred ({})",e.getReasonCode()); }
    }
    @Override public void disconnected(MqttDisconnectResponse response) { subscribed=false; log.info("MQTT disconnected ({})",response.getReturnCode()); }
    @Override public void mqttErrorOccurred(MqttException e) { log.warn("MQTT transport error ({})",e.getReasonCode()); }
    @Override public void deliveryComplete(IMqttToken token) { }
    @Override public void authPacketArrived(int code,MqttProperties properties) { }
    @PreDestroy public void close() throws MqttException {
        inboundExecutor.shutdownNow();
        telemetryExecutor.shutdownNow();
        client.disconnectForcibly(1000,1000,false); client.close(true);
    }
}
