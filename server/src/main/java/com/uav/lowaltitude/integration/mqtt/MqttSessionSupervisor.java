package com.uav.lowaltitude.integration.mqtt;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import jakarta.annotation.PreDestroy;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.uav.lowaltitude.integration.device.EnvironmentCredentialResolver;
import org.springframework.beans.factory.annotation.Value;
import com.uav.lowaltitude.modules.device.application.EoEdgeIngressService;
import com.uav.lowaltitude.modules.device.application.LingyunControlService;
import com.uav.lowaltitude.modules.device.application.MqttConfigurationService;
import com.uav.lowaltitude.modules.device.application.MqttIngressService;
import com.uav.lowaltitude.modules.device.domain.MqttConfiguration.Broker;
import com.uav.lowaltitude.modules.device.infrastructure.EoEdgeRepository;
import com.uav.lowaltitude.modules.device.infrastructure.MqttRepository;
import com.uav.lowaltitude.platform.time.AppClock;

/** A broker owns one persistent client and one database lease. Never shares the TCP lease table. */
@Component
@ConditionalOnProperty(name="app.mqtt.enabled",havingValue="true",matchIfMissing=true)
public class MqttSessionSupervisor {
    private final MqttRepository repository;
    private final MqttIngressService ingress;
    private final MqttConfigurationService configuration;
    private final MqttNetworkPolicy network;
    private final EnvironmentCredentialResolver credentials;
    private final AppClock clock;
    private final EoEdgeIngressService eoIngress;
    private final EoEdgeRepository eoEdges;
    private final LingyunControlService control;
    private final long heartbeatTimeout;
    private final String owner=UUID.randomUUID().toString();
    private final Map<String,Session> sessions=new ConcurrentHashMap<>();
    private boolean stopped;

    public MqttSessionSupervisor(MqttRepository repository,MqttIngressService ingress,MqttConfigurationService configuration,
            MqttNetworkPolicy network,EnvironmentCredentialResolver credentials,AppClock clock) {
        this(repository,ingress,configuration,network,credentials,clock,null,null,3000L,null);
    }
    public MqttSessionSupervisor(MqttRepository repository,MqttIngressService ingress,MqttConfigurationService configuration,
            MqttNetworkPolicy network,EnvironmentCredentialResolver credentials,AppClock clock,
            EoEdgeIngressService eoIngress,EoEdgeRepository eoEdges, long heartbeatTimeout) {
        this(repository,ingress,configuration,network,credentials,clock,eoIngress,eoEdges,heartbeatTimeout,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public MqttSessionSupervisor(MqttRepository repository,MqttIngressService ingress,MqttConfigurationService configuration,
            MqttNetworkPolicy network,EnvironmentCredentialResolver credentials,AppClock clock,
            EoEdgeIngressService eoIngress,EoEdgeRepository eoEdges,
            @Value("${app.eo-edge.heartbeat-timeout-millis:3000}") long heartbeatTimeout,
            LingyunControlService control) {
        this.repository=repository; this.ingress=ingress; this.configuration=configuration;
        this.network=network; this.credentials=credentials; this.clock=clock;
        this.eoIngress=eoIngress; this.eoEdges=eoEdges; this.heartbeatTimeout=heartbeatTimeout;
        this.control=control;
    }
    @Scheduled(fixedDelayString="${app.mqtt.reconcile-millis:1000}")
    public synchronized void reconcile() {
        if(stopped) return;
        try {
            repository.expire(clock.nowMillis());
            if (eoEdges != null) eoEdges.expire(clock.nowMillis(), heartbeatTimeout);
            Map<String,Broker> desired=new HashMap<>();
            for(Broker b:repository.brokers()) if(b.enabled() && configuration.sourceAllowed(b.sourceMode())) desired.put(b.brokerId(),b);
            for(String id:Set.copyOf(sessions.keySet())) {
                if(!desired.containsKey(id)) { close(sessions.remove(id)); repository.release(id,owner,clock.nowMillis()); }
            }
            for(Broker broker:desired.values()) reconcile(broker);
        } catch(RuntimeException unavailable) {
            // Database failure also revokes the local ability to receive; callbacks fail closed.
            sessions.values().forEach(this::close); sessions.clear();
        }
    }
    private void reconcile(Broker broker) {
        String id=broker.brokerId();
        if(!repository.claim(id,owner,clock.nowMillis())) { close(sessions.remove(id)); return; }
        Session session=sessions.computeIfAbsent(id,ignored -> new Session());
        if(session.version!=broker.version()) {
            close(session); session.version=broker.version(); session.retryAt=0; session.failures=0;
            session.pendingStatusCleanup.clear();
        }
        if(clock.nowMillis()<session.retryAt) return;
        try {
            if(session.client==null || !session.client.isConnected()) {
                close(session);
                if (eoEdges != null) eoEdges.subscribed(id, false);
                repository.connection(id,owner,"CONNECTING",null,clock.nowMillis());
                connect(broker,session);
            }
            refreshSubscriptions(broker,session);
            repository.connection(id,owner,"CONNECTED",null,clock.nowMillis());
            session.failures=0;
        } catch(Exception failed) {
            close(session);
            long delay=Math.min(60,1L << Math.min(session.failures++,6))*1000;
            session.retryAt=clock.nowMillis()+delay;
            String code=failed instanceof com.uav.lowaltitude.integration.device.ProtocolException p ? p.code() : "MQTT_CONNECT_OR_RECEIVE_FAILED";
            repository.connection(id,owner,"DISCONNECTED",code,clock.nowMillis());
            if (eoEdges != null) eoEdges.subscribed(id, false);
        }
    }
    private void connect(Broker broker,Session session) throws MqttException {
        configuration.validateConnection(broker);
        // Pin the validated resolution for this attempt; never let Paho resolve the supplied host again.
        InetAddress address=network.resolve(broker).get(0);
        String host=address.getHostAddress();
        String uri=(broker.tls()?"ssl://":"tcp://")+(host.contains(":")?"["+host+"]":host)+":"+broker.port();
        MqttAsyncClient client=new MqttAsyncClient(uri,broker.clientId(),new MemoryPersistence());
        session.client=client;
        client.setManualAcks(true);
        client.setCallback(new MqttCallback() {
            public void connectionLost(Throwable cause) { /* Scheduler handles retries; never log broker exceptions or secrets. */ }
            public void deliveryComplete(IMqttDeliveryToken token) { }
            public void messageArrived(String topic,MqttMessage message) throws Exception {
                long receivedAt=clock.nowMillis();
                if (topic.startsWith("iot-reporting/cmlc/edge/") && eoIngress != null)
                    eoIngress.receive(broker.brokerId(),owner,topic,message.getPayload(),message.getId(),message.getQos(),
                            message.isRetained(),message.isDuplicate(),receivedAt);
                else if (LingyunControlEnvelope.isControlRespTopic(topic) && control != null)
                    control.receive(broker.brokerId(),owner,topic,message.getPayload(),message.getQos(),
                            message.isRetained(),receivedAt);
                else
                    ingress.receive(broker.brokerId(),owner,topic,message.getPayload(),message.getId(),message.getQos(),
                            message.isRetained(),message.isDuplicate(),receivedAt);
                // Transaction interceptor has committed before receive returns. Throwing above leaves this packet unacknowledged.
                client.messageArrivedComplete(message.getId(),message.getQos());
            }
        });
        MqttConnectOptions options=new MqttConnectOptions();
        options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
        options.setCleanSession(false); options.setAutomaticReconnect(false);
        options.setConnectionTimeout(5); options.setKeepAliveInterval(10);
        if(broker.username()!=null && !broker.username().isBlank()) options.setUserName(broker.username());
        String password=credentials.resolve(broker.credentialRef());
        char[] passwordChars=password==null?null:password.toCharArray();
        if(passwordChars!=null) options.setPassword(passwordChars);
        if(broker.tls()) {
            options.setHttpsHostnameVerificationEnabled(false);
            options.setSSLHostnameVerifier((ignored,sslSession) -> javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(broker.host(),sslSession));
        }
        try {
            IMqttToken token=client.connect(options); token.waitForCompletion(7000);
            ingress.sessionStarted(broker.brokerId(),owner,token.getSessionPresent());
        } finally { if(passwordChars!=null) Arrays.fill(passwordChars,'\0'); }
    }
    private void refreshSubscriptions(Broker broker,Session session) throws MqttException {
        Set<String> desired=new HashSet<>(),disabled=new HashSet<>();
        Set<String> statusOnly = new HashSet<>();
        Map<String, String> edgeTopics = new HashMap<>();
        var bindings=repository.bindings(broker.brokerId());
        for(var b:bindings) {
            Set<String> target=b.enabled()?desired:disabled;
            target.add(b.topic(false)); target.add(b.topic(true));
            target.add(b.controlRespTopic());
        }
        if (eoEdges != null) {
            desired.addAll(eoEdges.reportingTopics(broker.brokerId()));
            statusOnly.addAll(eoEdges.videoStatus().topics(broker.brokerId()));
            statusOnly.removeAll(desired); // A topic needed by an existing protocol remains mandatory.
            desired.addAll(statusOnly);
            disabled.addAll(eoEdges.videoStatus().inactiveTopics(broker.brokerId()));
            for (var b : eoEdges.bindings(broker.brokerId())) {
                if (b.enabled()) edgeTopics.put(b.opsDeviceId(), b.reportingTopic());
                else {
                    edgeTopics.put(b.opsDeviceId(), null);
                    disabled.add(b.reportingTopic());
                }
            }
        }
        disabled.removeAll(desired);
        // A failed UNSUBACK may leave a QoS 0 subscription in the persistent broker session.
        // A topic now needed by an existing protocol is instead explicitly re-requested at QoS 1.
        session.pendingStatusCleanup.retainAll(statusOnly);
        clearDowngraded(session);
        long now = clock.nowMillis();
        session.retryStatusAfter.entrySet().removeIf(e -> !statusOnly.contains(e.getKey()) || e.getValue() <= now);
        desired.removeAll(session.retryStatusAfter.keySet());
        if(session.topics!=null && desired.equals(session.topics)) {
            syncEdgeMembers(session, edgeTopics, desired);
            if (eoEdges != null) {
                eoEdges.videoStatus().syncGranted(broker.brokerId(), desired);
                // A binding created and removed between refreshes never entered this session.
                if (!disabled.isEmpty()) eoEdges.videoStatus().released(broker.brokerId(), disabled);
            }
            return;
        }
        // Include disabled bindings after restarts: persistent broker sessions can retain old subscriptions.
        if(session.topics!=null) for(String topic:session.topics) if(!desired.contains(topic)) disabled.add(topic);
        if(!disabled.isEmpty()) {
            session.client.unsubscribe(disabled.toArray(String[]::new)).waitForCompletion(5000);
            if (eoEdges != null) eoEdges.videoStatus().released(broker.brokerId(), disabled);
        }
        subscribeMissing(session, desired, statusOnly, now);
        for(var b:bindings) repository.subscribed(b.opsDeviceId(),b.enabled());
        syncEdgeMembers(session, edgeTopics, desired);
        if (eoEdges != null) eoEdges.videoStatus().syncGranted(broker.brokerId(), desired);
        session.topics=desired;
    }

    // An edge may acquire or lose devices without changing its shared reporting topic.
    private void syncEdgeMembers(Session session, Map<String, String> members, Set<String> granted) {
        session.edgeAccepted.keySet().retainAll(members.keySet());
        members.forEach((id, topic) -> {
            boolean active = topic != null && granted.contains(topic);
            if (!Boolean.valueOf(active).equals(session.edgeAccepted.get(id))) {
                eoEdges.subscribedDevice(id, active);
                session.edgeAccepted.put(id, active);
            }
        });
    }

    private void clearDowngraded(Session session) throws MqttException {
        if (session.pendingStatusCleanup.isEmpty()) return;
        session.client.unsubscribe(session.pendingStatusCleanup.toArray(String[]::new)).waitForCompletion(5000);
        session.pendingStatusCleanup.clear();
    }

    /** Retain only confirmed QoS 1 topics. Never infer success from a missing or ambiguous grant. */
    private void subscribeMissing(Session session, Set<String> desired, Set<String> statusOnly, long now) throws MqttException {
        Set<String> missing = new HashSet<>(desired);
        if (session.topics != null) missing.removeAll(session.topics);
        if (missing.isEmpty()) return;
        String[] topics = missing.toArray(String[]::new);
        int[] qos = new int[topics.length];
        Arrays.fill(qos, 1);
        IMqttToken subscription = session.client.subscribe(topics, qos);
        subscription.waitForCompletion(5000);
        int[] grants = subscription.getGrantedQos();
        if (grants == null || grants.length != topics.length)
            throw new MqttException(MqttException.REASON_CODE_SUBSCRIBE_FAILED);
        boolean mustDisconnect = false;
        for (int i = 0; i < topics.length; i++) {
            if (grants[i] == 1) continue;
            if (!statusOnly.contains(topics[i]) || (grants[i] != 128 && grants[i] != 0)) {
                mustDisconnect = true;
                continue;
            }
            if (grants[i] == 0) session.pendingStatusCleanup.add(topics[i]);
            desired.remove(topics[i]);
        }
        // Broker sessions persist. Clear every downgraded read-only subscription even on fatal batches.
        clearDowngraded(session);
        if (mustDisconnect || desired.isEmpty())
            throw new MqttException(MqttException.REASON_CODE_SUBSCRIBE_FAILED);
        missing.removeAll(desired);
        for (String topic : missing) session.retryStatusAfter.put(topic, now + 60_000);
    }
    /**
     * Deliberately not synchronized with reconcile: command dispatchers publish while holding device row locks, and
     * reconcile writes those rows while holding this monitor, so sharing it deadlocks a restart (PostgreSQL waits forever).
     * A client closed by a concurrent reconcile fails this publish, which callers already record as an unknown result.
     */
    public void publish(String brokerId,String topic,byte[] payload) {
        Session session=sessions.get(brokerId);
        MqttAsyncClient client=session==null?null:session.client;
        if(client==null || !client.isConnected())
            throw new IllegalStateException("MQTT_NOT_CONNECTED");
        try {
            MqttMessage message=new MqttMessage(payload);
            message.setQos(1); message.setRetained(false);
            client.publish(topic,message).waitForCompletion(5000);
        } catch(MqttException ex) { throw new IllegalStateException("MQTT_PUBLISH_FAILED", ex); }
    }
    private void close(Session session) {
        if(session==null) return;
        MqttAsyncClient client=session.client; session.client=null; session.topics=null;
        session.retryStatusAfter.clear();
        session.edgeAccepted.clear();
        if(client==null) return;
        try { client.disconnectForcibly(0,1000,false); } catch(Exception ignored) { }
        try { client.close(true); } catch(Exception ignored) { }
    }
    @PreDestroy
    public synchronized void shutdown() {
        stopped=true;
        for(var entry:sessions.entrySet()) {
            close(entry.getValue());
            try { repository.release(entry.getKey(),owner,clock.nowMillis()); } catch(RuntimeException ignored) { }
        }
        sessions.clear();
    }
    private static final class Session {
        volatile MqttAsyncClient client;
        Set<String> topics;
        final Map<String, Long> retryStatusAfter = new HashMap<>();
        final Map<String, Boolean> edgeAccepted = new HashMap<>();
        final Set<String> pendingStatusCleanup = new HashSet<>();
        long version=-1,retryAt;
        int failures;
    }
}
