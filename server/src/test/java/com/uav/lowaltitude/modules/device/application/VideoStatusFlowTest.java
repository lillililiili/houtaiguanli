package com.uav.lowaltitude.modules.device.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.uav.lowaltitude.integration.mqtt.EoEdgeEnvelope;
import com.uav.lowaltitude.modules.device.api.VideoStatusBindingController;
import com.uav.lowaltitude.modules.device.domain.MqttConfiguration.Broker;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.EoEdgeRepository;
import com.uav.lowaltitude.modules.device.infrastructure.LiveVideoDeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.MqttRepository;
import com.uav.lowaltitude.modules.fusion.application.FusionProperties;
import com.uav.lowaltitude.modules.identity.application.AccessService;
import com.uav.lowaltitude.modules.identity.application.IdempotencyGuard;
import com.uav.lowaltitude.modules.identity.domain.UserType;
import com.uav.lowaltitude.platform.audit.AuditService;
import com.uav.lowaltitude.platform.security.AuthUser;
import com.uav.lowaltitude.platform.time.AppClock;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/** In-process SQL and synthetic messages. No Spring application, broker, video or command dispatcher. */
class VideoStatusFlowTest {
    private static final String TOPIC = "iot-reporting/cmlc/edge/testEdge";
    private final ObjectMapper json = new ObjectMapper();
    private long now = 1800000000000L;
    private int packet;
    private EoEdgeIngressService ingress;
    private EoSituationService situation;
    private JdbcTemplate db;

    @Test void bindingThroughReadbackAndExpiryPreservesTheVideoIdentity() {
        var data = new SingleConnectionDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE", true);
        try {
            db = new JdbcTemplate(data);
            new ResourceDatabasePopulator(new ClassPathResource("video-status-fixture.sql"),
                    new ClassPathResource("db/migration/V202612280001__eo_video_status_binding.sql")).execute(data);
            new TransactionTemplate(new DataSourceTransactionManager(data)).executeWithoutResult(tx -> {
                exercise();
                tx.setRollbackOnly();
            });
        } finally {
            data.destroy();
        }
    }

    private void exercise() {
        var clock = mock(AppClock.class);
        when(clock.nowMillis()).thenAnswer(call -> now);
        var actor = new AuthUser("tester","operator","",UserType.BACKEND_ROLE,1,false,"ALL");
        var permissions = mock(DeviceAccessPolicy.class);
        when(permissions.requireDevicesOperate()).thenReturn(actor);
        var rows = new DeviceRepository(db,clock,null);
        var catalog = new DeviceService(rows,permissions,clock,null,null,json,null,null,null,null,null,new FusionProperties(),null);
        var edges = new EoEdgeRepository(db);
        var passive = edges.videoStatus();
        var broker = mock(Broker.class);
        when(broker.brokerId()).thenReturn("testBroker");
        when(broker.enabled()).thenReturn(true);
        when(broker.sourceMode()).thenReturn("live");
        when(broker.ownerOrgId()).thenReturn("org");
        when(broker.districtId()).thenReturn("area");
        when(broker.allowedCidrs()).thenReturn("present");
        when(broker.username()).thenReturn("present");
        when(broker.credentialRef()).thenReturn("present");
        var mqtt = spy(new MqttRepository(db));
        doReturn(broker).when(mqtt).broker(eq("testBroker"),anyBoolean());
        ingress = new EoEdgeIngressService(edges,mqtt,clock,json);
        var api = new VideoStatusBindingController(new VideoStatusBindingService(passive,rows,
                new LiveVideoDeviceRepository(db),mqtt,catalog,permissions,mock(AccessService.class),
                mock(IdempotencyGuard.class),clock,mock(AuditService.class)));
        var protocol = new ProtocolStatusService(permissions,rows,null,json,null);
        var policy = new EoTrackingPolicy(null,clock,null,edges,null,true,false,15000,3000,300000);
        situation = new EoSituationService(catalog,edges,null,policy,json,clock,30000);
        assertThat(situation.read(1,20).total()).isOne();
        assertThat(view().eoStatusBound()).isFalse();
        assertThat(passive.change("video",0,true,"testBroker","testEdge","cam","other","area",now)).isFalse();
        assertThat(protocol.get("video").connectionState()).isEqualTo("NOT_APPLICABLE");
        api.change("video",new VideoStatusBindingController.Input(0,true,"testBroker","testEdge","cam"),"bind");
        assertThat(passive.topics("testBroker")).containsExactly(TOPIC);
        assertThat(catalog.detail("video").device().eoStatusBound()).isTrue();
        assertThat(catalog.detail("video").device().eoStatusSubscribed()).isFalse();
        assertThat(protocol.get("video").details()).containsEntry("control_supported",false);
        var calibrated = Map.<String,Object>of("panOrientAngle",-25,"tiltOrientAngle",5,"hfov",30,"vfov",15,
                "angleReference","TRUE_NORTH","angleUnit","DEG","calibrated",true,"platformTaskId","untrusted");
        send("HeartBeat",calibrated);
        assertThat(catalog.state("video").lastHeartbeatAt()).isNull();
        passive.syncGranted("testBroker", Set.of(TOPIC));
        send("CameraStatus",calibrated);
        assertThat(view().eoStatusSubscribed()).isTrue();
        assertThat(view().connectivity()).isEqualTo("UNKNOWN");
        assertThat(view().azimuthDeg()).isNull();
        send("HeartBeat",calibrated);
        long last = now;
        assertThat(view().azimuthDeg()).isEqualTo(335.0);
        assertThat(view().taskId()).isNull();
        assertThat(rows.eoAvailability("org","area")).isEqualTo(new DeviceRepository.EoAvailability(1,0,1));
        assertThat(view().connectivity()).isEqualTo("ONLINE");
        assertThat(catalog.detail("video").device().healthCode()).isEqualTo("UNKNOWN");
        assertThat(protocol.get("video").blockingReason()).isNull();
        var old = EoEdgeEnvelope.encode("HeartBeat","testEdge",last-1,Map.of("deviceId","cam","workState",0,
                "codeStatus",200,"cameraStatus",calibrated));
        ingress.receive("testBroker","worker",TOPIC,old,++packet,1,false,false,++now);
        assertThat(view().lastHeartbeatAt()).isEqualTo(last);
        send("CameraStatus",Map.of());
        assertThat(view().azimuthDeg()).isEqualTo(335.0);
        send("CameraStatus",Map.of("panOrientAngle",12));
        assertThat(view().reason()).isEqualTo("CAMERA_REFERENCE_UNKNOWN");
        send("CameraStatus",calibrated);
        assertThat(view().lastHeartbeatAt()).isEqualTo(last);
        now = last + 3000;
        assertThat(view().connectivity()).isEqualTo("OFFLINE");
        assertThat(view().azimuthDeg()).isNull();
        edges.expire(now,3000);
        send("HeartBeat",calibrated);
        assertThat(view().status()).isEqualTo("READY");
        db.update("UPDATE mqtt_session_lease SET lease_until=?",now);
        assertThat(view().eoStatusSubscribed()).isFalse();
        assertThat(view().azimuthDeg()).isNull();
        db.update("UPDATE mqtt_session_lease SET lease_until=?",now+10000);
        api.change("video",new VideoStatusBindingController.Input(1,false,null,null,null),"unbind");
        send("HeartBeat",calibrated);
        var device = catalog.detail("video").device();
        assertThat(device.eoStatusBound()).isFalse();
        assertThat(view().azimuthDeg()).isNull();
        assertThat(device.lastHeartbeatAt()).isNull();
        assertThat(device.connectivity()).isEqualTo("UNKNOWN");
        assertThat(device.protocolCode()).isEqualTo("EO_VIDEO_ONLY_V1");
        assertThat(edges.binding("video",false)).isNull();
        assertThat(passive.topics("testBroker")).isEmpty();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM device_command",Integer.class)).isZero();
        assertThat(passive.change("video",2,true,"testBroker","testEdge","cam","org","area",now)).isTrue();
        passive.syncGranted("testBroker",Set.of(TOPIC));
        assertThat(view().lastHeartbeatAt()).isNull();
        assertThat(view().azimuthDeg()).isNull();
        send("HeartBeat",calibrated);
        assertThat(view().status()).isEqualTo("READY");
        db.update("UPDATE device_business_scope SET owner_org_id='changed' WHERE ops_device_id='video'");
        assertThat(passive.topics("testBroker")).isEmpty();
        assertThat(view().eoStatusSubscribed()).isFalse();
        assertThat(view().azimuthDeg()).isNull();
        assertThat(passive.lock("testEdge","cam")).isNull();
    }

    private void send(String event, Map<String,Object> camera) {
        var frame = EoEdgeEnvelope.encode(event,"testEdge",++now,Map.of("deviceId","cam","workState",0,
                "codeStatus",200,"cameraStatus",camera));
        ingress.receive("testBroker","worker",TOPIC,frame,++packet,1,false,false,now);
    }

    private EoSituationService.Item view() {
        return situation.read(1,20).items().get(0);
    }
}
