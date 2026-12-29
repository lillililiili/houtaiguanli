package com.uav.lowaltitude.modules.device.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;
import com.uav.lowaltitude.modules.device.api.VideoStatusBindingController;
import com.uav.lowaltitude.modules.device.api.VideoStatusBindingController.Input;
import com.uav.lowaltitude.modules.device.application.DeviceService.DeviceDetail;
import com.uav.lowaltitude.modules.device.application.DeviceService.DeviceSummary;
import com.uav.lowaltitude.modules.device.domain.MqttConfiguration.Broker;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.LiveVideoDeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.MqttRepository;
import com.uav.lowaltitude.modules.device.infrastructure.VideoStatusRepository;
import com.uav.lowaltitude.modules.identity.application.AccessService;
import com.uav.lowaltitude.modules.identity.application.IdempotencyGuard;
import com.uav.lowaltitude.modules.identity.application.UnitManagementAccessService;
import com.uav.lowaltitude.modules.identity.domain.UserType;
import com.uav.lowaltitude.platform.api.ApiException;
import com.uav.lowaltitude.platform.audit.AuditService;
import com.uav.lowaltitude.platform.security.AuthContext;
import com.uav.lowaltitude.platform.security.AuthUser;
import com.uav.lowaltitude.platform.security.BackendOnly;
import com.uav.lowaltitude.platform.security.UnitOperationsContext;
import com.uav.lowaltitude.platform.time.AppClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class VideoStatusBindingServiceTest {
    private static final ObjectMapper JSON = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    private static final AuthUser ACTOR = new AuthUser("tester", "operator", "", UserType.BACKEND_ROLE, 1, false, "ALL");
    private final VideoStatusRepository bindings = mock(VideoStatusRepository.class);
    private final DeviceRepository devices = mock(DeviceRepository.class);
    private final LiveVideoDeviceRepository videos = mock(LiveVideoDeviceRepository.class);
    private final MqttRepository mqtt = mock(MqttRepository.class);
    private final DeviceService catalog = mock(DeviceService.class);
    private final DeviceAccessPolicy permissions = mock(DeviceAccessPolicy.class);
    private final AccessService access = mock(AccessService.class);
    private final IdempotencyGuard keys = mock(IdempotencyGuard.class);
    private final AppClock clock = mock(AppClock.class);
    private final AuditService audit = mock(AuditService.class);
    private final DeviceSummary device = mock(DeviceSummary.class);
    private final Broker broker = mock(Broker.class);
    private final DeviceDetail after = mock(DeviceDetail.class);
    private final VideoStatusBindingService service = new VideoStatusBindingService(bindings, devices, videos,
            mqtt, catalog, permissions, access, keys, clock, audit);
    private final VideoStatusBindingController controller = new VideoStatusBindingController(service);

    @BeforeEach
    void setUp() {
        when(permissions.requireDevicesOperate()).thenReturn(ACTOR);
        DeviceDetail before = mock(DeviceDetail.class);
        when(before.device()).thenReturn(device);
        when(catalog.detail("dev")).thenReturn(before);
        when(device.deviceId()).thenReturn("dev");
        when(device.protocolCode()).thenReturn(DeviceProtocolCodes.EO_VIDEO_ONLY_V1);
        when(device.deviceTypeCode()).thenReturn("eo");
        when(device.sourceMode()).thenReturn("live");
        when(device.enabled()).thenReturn(true);
        when(device.ownerOrgId()).thenReturn("unit");
        when(device.districtId()).thenReturn("area");
        when(videos.activeScope("unit", "area")).thenReturn(true);
        when(mqtt.broker("msg", true)).thenReturn(broker);
        when(broker.brokerId()).thenReturn("msg");
        when(broker.enabled()).thenReturn(true);
        when(broker.sourceMode()).thenReturn("live");
        when(broker.ownerOrgId()).thenReturn("unit");
        when(broker.districtId()).thenReturn("area");
        when(broker.username()).thenReturn("present");
        when(broker.credentialRef()).thenReturn("present");
        when(broker.allowedCidrs()).thenReturn("present");
        when(clock.nowMillis()).thenReturn(42L);
    }

    @Test
    void bindAcceptsVersionZeroAndReturnsReadbackWithRedactedAudit() throws Exception {
        assertTrue(VideoStatusBindingController.class.isAnnotationPresent(BackendOnly.class));
        assertTrue(VideoStatusBindingService.class.getMethod("change", String.class, long.class, boolean.class,
                String.class, String.class, String.class, String.class).isAnnotationPresent(Transactional.class));
        var input = JSON.readValue("""
                {"version":0,"bound":true,"broker_id":"msg","edge_id":"ed-1","external_device_id":"cam_1.2"}
                """, Input.class);
        when(bindings.change("dev", 0L, true, "msg", "ed-1", "cam_1.2", "unit", "area", 42L))
                .thenAnswer(i -> { when(catalog.detail("dev")).thenReturn(after); return true; });
        assertSame(after, controller.change("dev", input, "test-key").getData());
        verify(permissions).requireDevicesOperate();
        verify(access).requireTuple("unit", "area");
        verify(keys).claim(eq("test-key"), contains("dev:0:true:msg:ed-1:cam_1.2"));
        verify(mqtt).broker("msg", true);
        verifyNoMoreInteractions(mqtt);
        verify(devices).addEvent(anyString(), eq("dev"), eq("VIDEO_STATUS_BOUND"), eq("INFO"),
                eq("已添加光电只读状态绑定，等待设备上报"), eq(42L), eq(false));
        verify(audit).record("tester", "operator", "video_status_bind", "device", "dev",
                "已添加光电只读状态绑定，等待设备上报", null);
        verifyNoMoreInteractions(devices, audit);
    }

    @Test
    void disabledDeviceCanUnbindEvenIfTheBrokerIsGone() throws Exception {
        when(device.enabled()).thenReturn(false);
        when(bindings.change("dev", 0L, false, null, null, null, "unit", "area", 42L)).thenReturn(true);
        controller.change("dev", JSON.readValue("""
                {"version":0,"bound":false}
                """, Input.class), "test-key");
        verifyNoInteractions(mqtt);
        verify(audit).record("tester", "operator", "video_status_unbind", "device", "dev",
                "已解除光电只读状态绑定", null);
        verify(devices).addEvent(anyString(), eq("dev"), eq("VIDEO_STATUS_UNBOUND"), eq("INFO"),
                eq("已解除光电只读状态绑定"), eq(42L), eq(false));
    }

    @Test
    void missingCoercedAndUnexpectedFieldsAreRejectedBeforeMutation() {
        for (String body : new String[] {
                "{}", "{\"version\":0}", "{\"bound\":false}", "{\"version\":0.2,\"bound\":false}",
                "{\"version\":0,\"bound\":0}", "{\"version\":0,\"bound\":\"false\"}",
                "{\"version\":0,\"bound\":false,\"edge_id\":\"ed\"}", "{\"version\":0,\"bound\":true}",
                "{\"version\":0,\"bound\":true,\"broker_id\":\"msg\",\"edge_id\":\"ed\",\"external_device_id\":1}"
        }) {
            assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class, () -> JSON.readValue(body, Input.class));
        }
    }

    @Test
    void pathWildcardSpecialCharactersAndOversizedIdentifiersAreRejected() {
        for (String bad : new String[] { null, "", "a b", "#", "a+", "a/b", "a\\b", "a..b", "$SYS", "a\n", "*", "a:b" }) {
            rejects("VALIDATION_ERROR", () -> service.change("dev", 0, true, "msg", bad, "cam", "test-key"));
        }
        rejects("VALIDATION_ERROR", () -> service.change("dev", 0, true, "x".repeat(37), "ed", "cam", "test-key"));
        rejects("VALIDATION_ERROR", () -> service.change("dev", 0, true, "msg", "x".repeat(65), "cam", "test-key"));
        rejects("VALIDATION_ERROR", () -> service.change("dev", 0, true, "msg", "ed", "x".repeat(33), "test-key"));
        rejects("VALIDATION_ERROR", () -> service.change("dev", 0, false, "msg", null, null, "test-key"));
        rejects("VALIDATION_ERROR", () -> service.change("dev", -1, false, null, null, null, "test-key"));
        verifyNoInteractions(catalog, keys, mqtt, bindings, audit, devices);
    }

    @Test
    void unitContextAndFrontendRoleCannotUsePlatformEntry() {
        var unitAccess = mock(UnitManagementAccessService.class);
        when(unitAccess.require("devices.op")).thenReturn("unit");
        AuthContext.set(ACTOR);
        try {
            rejects("BACKEND_ACCESS_DENIED", () -> new UnitOperationsContext(unitAccess)
                    .call(UnitOperationsContext.Family.DEVICES, "devices.op", this::bind));
        } finally {
            AuthContext.clear();
        }
        when(permissions.requireDevicesOperate()).thenReturn(new AuthUser("a", "b", "", "FRONTEND", 1, false, "ALL"));
        rejects("BACKEND_ACCESS_DENIED", this::bind);
        verifyNoInteractions(catalog, keys, mqtt, bindings, audit, devices);
    }

    @Test
    void deniedScopeStaleVersionsAndDuplicateKeysCannotChangeBindings() {
        when(device.version()).thenReturn(1L, 0L);
        rejects("VERSION_CONFLICT", this::bind);
        doThrow(new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_REPLAY", "")).when(keys).claim(anyString(), anyString());
        rejects("IDEMPOTENCY_REPLAY", this::bind);
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "DATA_SCOPE_FORBIDDEN", "")).when(access).requireTuple("unit", "area");
        rejects("DATA_SCOPE_FORBIDDEN", this::bind);
        verifyNoInteractions(mqtt, bindings, audit, devices);
    }

    @Test
    void bindRequiresActiveLiveVideoDeviceWithActiveOwnership() {
        when(device.enabled()).thenReturn(false, true);
        rejects("VIDEO_STATUS_DEVICE_UNAVAILABLE", this::bind);
        when(device.simulated()).thenReturn(true, false);
        rejects("VIDEO_STATUS_DEVICE_UNAVAILABLE", this::bind);
        when(device.sourceMode()).thenReturn("replay", "live");
        rejects("VIDEO_STATUS_DEVICE_UNAVAILABLE", this::bind);
        when(device.protocolCode()).thenReturn(DeviceProtocolCodes.EO_EDGE_MQTT_20250826, DeviceProtocolCodes.EO_VIDEO_ONLY_V1);
        rejects("VIDEO_STATUS_DEVICE_UNAVAILABLE", this::bind);
        when(videos.activeScope("unit", "area")).thenReturn(false);
        rejects("VIDEO_STATUS_DEVICE_UNAVAILABLE", this::bind);
        verifyNoInteractions(keys, mqtt, bindings, audit, devices);
    }

    @Test
    void brokerMustBeEnabledLiveSameExactScopeAndConfigured() {
        when(mqtt.broker("msg", true)).thenReturn(null, broker);
        rejects("VIDEO_STATUS_BROKER_UNAVAILABLE", this::bind);
        when(broker.enabled()).thenReturn(false, true);
        rejects("VIDEO_STATUS_BROKER_UNAVAILABLE", this::bind);
        when(broker.sourceMode()).thenReturn("replay", "live");
        rejects("VIDEO_STATUS_BROKER_UNAVAILABLE", this::bind);
        when(broker.ownerOrgId()).thenReturn("subunit", "unit");
        rejects("VIDEO_STATUS_BROKER_UNAVAILABLE", this::bind);
        when(broker.districtId()).thenReturn("other", "area");
        rejects("VIDEO_STATUS_BROKER_UNAVAILABLE", this::bind);
        when(broker.username()).thenReturn("", "present");
        rejects("VIDEO_STATUS_BROKER_UNAVAILABLE", this::bind);
        when(broker.credentialRef()).thenReturn(null, "present");
        rejects("VIDEO_STATUS_BROKER_UNAVAILABLE", this::bind);
        when(broker.allowedCidrs()).thenReturn("");
        rejects("VIDEO_STATUS_BROKER_UNAVAILABLE", this::bind);
        verifyNoInteractions(bindings, audit, devices);
    }

    @Test
    void missingOperationPermissionCannotReadOrChangeConfiguration() {
        when(permissions.requireDevicesOperate()).thenThrow(new ApiException(HttpStatus.FORBIDDEN, "DENIED", ""));
        rejects("DENIED", this::bind);
        verifyNoInteractions(catalog, keys, mqtt, bindings, audit, devices);
    }

    @Test
    void auditFailureAfterAWriteTriggersRollbackAndNoSuccessReadback() {
        var transactions = mock(PlatformTransactionManager.class);
        var status = mock(TransactionStatus.class);
        when(transactions.getTransaction(any())).thenReturn(status);
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(transactions);
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(service);
        proxy.addAdvice(interceptor);
        var transactional = (VideoStatusBindingService) proxy.getProxy();
        when(bindings.change("dev", 0L, false, null, null, null, "unit", "area", 42L)).thenReturn(true);
        doThrow(new IllegalStateException()).when(audit)
                .record(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), isNull());

        assertThrows(IllegalStateException.class,
                () -> transactional.change("dev", 0L, false, null, null, null, "test-key"));
        verify(transactions).rollback(status);
        verify(transactions, never()).commit(any());
        verify(catalog, times(1)).detail("dev");
    }

    @Test
    void racedOrConflictingAssociationCannotEmitSuccessOrLeakDetails() {
        when(bindings.change("dev", 0L, true, "msg", "ed", "cam", "unit", "area", 42L))
                .thenReturn(false).thenThrow(new DataIntegrityViolationException("sensitive-marker"));
        rejects("VIDEO_STATUS_BINDING_CONFLICT", this::bind);
        var conflict = rejects("VIDEO_STATUS_BINDING_CONFLICT", this::bind);
        assertFalse(conflict.getMessage().contains("sensitive-marker"));
        verifyNoInteractions(devices, audit);
    }

    private DeviceDetail bind() {
        return service.change("dev", 0L, true, "msg", "ed", "cam", "test-key");
    }

    private static ApiException rejects(String code, Executable attempt) {
        var failure = assertThrows(ApiException.class, attempt);
        assertEquals(code, failure.getCode());
        return failure;
    }
}
