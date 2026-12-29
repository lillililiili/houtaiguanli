package com.uav.lowaltitude.integration.mqtt;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.uav.lowaltitude.integration.device.EnvironmentCredentialResolver;
import com.uav.lowaltitude.modules.device.application.MqttConfigurationService;
import com.uav.lowaltitude.modules.device.application.MqttIngressService;
import com.uav.lowaltitude.modules.device.domain.MqttConfiguration.Broker;
import com.uav.lowaltitude.modules.device.infrastructure.EoEdgeRepository;
import com.uav.lowaltitude.modules.device.infrastructure.MqttRepository;
import com.uav.lowaltitude.modules.device.infrastructure.VideoStatusRepository;
import com.uav.lowaltitude.platform.time.AppClock;
import java.net.InetAddress;
import java.util.*;
import org.eclipse.paho.client.mqttv3.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs the scheduler against a constructed in-memory Paho double. No network, broker, or device. */
class SharedVideoSubscriptionTest {
    private static final String SERVICE="test-service", OLD="prior", NEW="passive";
    private final MqttRepository repo=mock(MqttRepository.class);
    private final EoEdgeRepository edges=mock(EoEdgeRepository.class);
    private final VideoStatusRepository video=mock(VideoStatusRepository.class);
    private final MqttConfigurationService config=mock(MqttConfigurationService.class);
    private final MqttNetworkPolicy network=mock(MqttNetworkPolicy.class);
    private final AppClock clock=mock(AppClock.class);
    private final Broker broker=mock(Broker.class);
    private final MqttSessionSupervisor supervisor=new MqttSessionSupervisor(repo,mock(MqttIngressService.class),
        config,network,mock(EnvironmentCredentialResolver.class),clock,null,edges,3000L);
    private final List<List<String>> requests=new ArrayList<>(),removed=new ArrayList<>();
    private final List<String> states=new ArrayList<>();
    private final List<Set<String>> grants=new ArrayList<>();
    private long now=100_000L;
    private int result=128, otherGrant=1;
    private boolean closed, failedCleanup;

    private org.mockito.MockedConstruction<MqttAsyncClient> fixture(){
        when(repo.brokers()).thenReturn(List.of(broker));
        when(repo.claim(eq(SERVICE),anyString(),anyLong())).thenReturn(true);
        when(broker.brokerId()).thenReturn(SERVICE);
        when(broker.enabled()).thenReturn(true);
        when(broker.sourceMode()).thenReturn("live");
        when(config.sourceAllowed("live")).thenReturn(true);
        when(network.resolve(broker)).thenReturn(List.of(InetAddress.getLoopbackAddress()));
        when(clock.nowMillis()).thenAnswer(i->now);
        when(edges.videoStatus()).thenReturn(video);
        when(edges.reportingTopics(SERVICE)).thenReturn(List.of(OLD));
        doAnswer(i->{states.add(i.getArgument(2));return null;}).when(repo).connection(eq(SERVICE),anyString(),anyString(),nullable(String.class),anyLong());
        doAnswer(i->{grants.add(Set.copyOf(i.<Set<String>>getArgument(1)));return null;}).when(video).syncGranted(eq(SERVICE),anySet());
        return mockConstruction(MqttAsyncClient.class,(client,context)->{
            when(client.isConnected()).thenReturn(true);
            when(client.connect(any(MqttConnectOptions.class))).thenReturn(mock(IMqttToken.class));
            when(client.unsubscribe(any(String[].class))).thenAnswer(i->{
                if (failedCleanup) throw new MqttException(MqttException.REASON_CODE_CLIENT_TIMEOUT);
                removed.add(List.copyOf(Arrays.asList((String[])i.getArgument(0))));
                return mock(IMqttToken.class);
            });
            when(client.subscribe(any(String[].class),any(int[].class))).thenAnswer(i->{
                String[] topics=i.getArgument(0);
                requests.add(List.copyOf(Arrays.asList(topics)));
                int[] ack=Arrays.stream(topics).mapToInt(t->NEW.equals(t)?result:otherGrant).toArray();
                var receipt=mock(IMqttToken.class);
                when(receipt.getGrantedQos()).thenReturn(result == -2 ? (int[])null : result == -1 ? new int[0] : ack);
                return receipt;
            });
            doAnswer(i->{closed=true;return null;}).when(client).close(true);
        });
    }

    @Test void rejectedNewStatusDoesNotDropExistingSession(){
        try (var clients=fixture()) {
            supervisor.reconcile();
            assertEquals(List.of("CONNECTING","CONNECTED"),states);
            assertEquals(List.of(List.of(OLD)),requests);
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertFalse(closed);
            assertEquals("CONNECTED",states.get(states.size()-1));
            assertEquals(Set.of(OLD),grants.get(grants.size()-1));
            assertEquals(List.of(List.of(OLD),List.of(NEW)),requests);
            assertEquals(1,clients.constructed().size());
        }
    }

    @Test void mixedGrantDowngradeLeavesOnlyConfirmedTopicsThenRetries() {
        result=0;
        try (var clients=fixture()) {
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertFalse(closed);
            assertEquals(Set.of(OLD),grants.get(grants.size()-1));
            assertEquals(List.of(List.of(NEW)),removed);
            assertEquals(1,requests.size());
            assertEquals(Set.of(OLD,NEW),Set.copyOf(requests.get(0)));
            now+=1000; supervisor.reconcile();
            assertEquals(1,requests.size());
            assertEquals(Set.of(OLD),grants.get(grants.size()-1));
            now+=60_000L;result=1;supervisor.reconcile();
            assertEquals(List.of(NEW),requests.get(1));
            assertEquals(Set.of(OLD,NEW),grants.get(grants.size()-1));
            assertEquals(1,clients.constructed().size());
            assertFalse(closed);
        }
    }

    @Test void sharedTopicIsNeverTreatedAsOptional(){
        try (var clients=fixture()) {
            when(edges.reportingTopics(SERVICE)).thenReturn(List.of(OLD,NEW));
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertTrue(closed);
            assertEquals("DISCONNECTED",states.get(states.size()-1));
            assertTrue(grants.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-2, -1, 2})
    void ambiguousGrantCannotPreserveAStaleSubscription(int malformed){
        try (var clients=fixture()) {
            supervisor.reconcile();
            assertFalse(closed);
            clearInvocations(edges);
            result=malformed;
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertTrue(closed);
            assertEquals("DISCONNECTED",states.get(states.size()-1));
            assertEquals(1,grants.size());
            verify(edges,atLeastOnce()).subscribed(SERVICE,false);
        }
    }

    @Test void canceledDenialDoesNotSuppressLaterBindingOrUnsubscribeOldTopic(){
        try (var clients=fixture()) {
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertEquals(Set.of(OLD),grants.get(grants.size()-1));
            when(video.topics(SERVICE)).thenReturn(List.of());
            supervisor.reconcile();
            now+=1000; result=1;
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertEquals(List.of(NEW),requests.get(1));
            assertEquals(Set.of(OLD,NEW),grants.get(grants.size()-1));
            when(video.topics(SERVICE)).thenReturn(List.of(OLD));
            supervisor.reconcile();
            assertEquals(List.of(List.of(NEW)),removed);
            assertEquals(Set.of(OLD),grants.get(grants.size()-1));
            assertEquals(2,requests.size());
            assertFalse(closed);
            assertEquals(1,clients.constructed().size());
        }
    }

    @Test void temporaryDenialDoesNotPreventMandatoryRetry(){
        try (var clients=fixture()) {
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertFalse(closed);
            when(edges.reportingTopics(SERVICE)).thenReturn(List.of(OLD,NEW));
            supervisor.reconcile();
            assertEquals(List.of(NEW),requests.get(1));
            assertTrue(closed);
        }
    }

    @Test void badUnsubscribeFailsClosed(){
        result=0;
        failedCleanup=true;
        try (var clients=fixture()) {
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertTrue(closed);
            assertEquals("DISCONNECTED",states.get(states.size()-1));
            assertTrue(grants.isEmpty());
        }
    }

    @Test void soleDowngradeMustBeRemovedBeforeSessionIsClosed(){
        result=0;
        try (var clients=fixture()) {
            when(edges.reportingTopics(SERVICE)).thenReturn(List.of());
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertEquals(List.of(List.of(NEW)),removed);
            assertTrue(closed);
            assertTrue(grants.isEmpty());
        }
    }

    @Test void requiredFailureDoesNotSkipCleanupOfDowngradedStatus(){
        result=0;
        otherGrant=128;
        try (var clients=fixture()) {
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertEquals(List.of(List.of(NEW)),removed);
            assertTrue(closed);
            assertTrue(grants.isEmpty());
        }
    }

    @Test void replacingOldWithOnlyDowngradedStatusNeverLeavesTheNewSubscription(){
        result=0;
        try (var clients=fixture()) {
            supervisor.reconcile();
            when(edges.reportingTopics(SERVICE)).thenReturn(List.of());
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertEquals(List.of(List.of(OLD),List.of(NEW)),removed);
            assertTrue(closed);
        }
    }

    @Test void membershipChangesUnderAnAlreadyConfirmedTopicWithoutResubscribing(){
        try (var clients=fixture()) {
            when(edges.reportingTopics(SERVICE)).thenReturn(List.of());
            when(video.topics(SERVICE)).thenReturn(List.of(OLD));
            supervisor.reconcile();
            var bound = mock(com.uav.lowaltitude.modules.device.domain.EoEdgeConfiguration.Binding.class);
            when(bound.opsDeviceId()).thenReturn("alt");
            when(bound.enabled()).thenReturn(true);
            when(bound.reportingTopic()).thenReturn(OLD);
            when(edges.bindings(SERVICE)).thenReturn(List.of(bound));
            when(edges.reportingTopics(SERVICE)).thenReturn(List.of(OLD));
            supervisor.reconcile();
            supervisor.reconcile();
            verify(edges,times(1)).subscribedDevice("alt",true);
            when(bound.enabled()).thenReturn(false);
            when(edges.reportingTopics(SERVICE)).thenReturn(List.of());
            supervisor.reconcile();
            supervisor.reconcile();
            verify(edges,times(1)).subscribedDevice("alt",false);
            assertEquals(List.of(List.of(OLD)),requests);
            assertTrue(removed.isEmpty());
            assertEquals(Set.of(OLD),grants.get(grants.size()-1));
            assertFalse(closed);
        }
    }

    @Test void failedCleanupIsRetriedBeforeContinuingTheSamePersistentSession(){
        result=0;
        failedCleanup=true;
        try (var clients=fixture()) {
            when(video.topics(SERVICE)).thenReturn(List.of(NEW));
            supervisor.reconcile();
            assertTrue(closed);
            assertTrue(grants.isEmpty());
            now+=2000;
            failedCleanup=false;
            result=128;
            supervisor.reconcile();
            assertEquals(2,clients.constructed().size());
            assertEquals(List.of(List.of(NEW)),removed);
            assertEquals(Set.of(OLD),grants.get(grants.size()-1));
        }
    }

    @Test void twoPassiveDevicesDoNotShareTheDeniedStatus(){
        try (var clients=fixture()) {
            when(edges.reportingTopics(SERVICE)).thenReturn(List.of());
            when(video.topics(SERVICE)).thenReturn(List.of(OLD,NEW));
            supervisor.reconcile();
            assertFalse(closed);
            assertEquals(Set.of(OLD),grants.get(grants.size()-1));
            now+=60_001L;
            result=1;
            supervisor.reconcile();
            assertEquals(List.of(NEW),requests.get(1));
            assertEquals(Set.of(OLD,NEW),grants.get(grants.size()-1));
            assertEquals(1,clients.constructed().size());
        }
    }
}
