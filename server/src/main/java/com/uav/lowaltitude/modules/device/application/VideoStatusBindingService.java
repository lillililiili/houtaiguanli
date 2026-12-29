package com.uav.lowaltitude.modules.device.application;

import java.util.UUID;
import java.util.regex.Pattern;
import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;
import com.uav.lowaltitude.modules.device.application.DeviceService.DeviceDetail;
import com.uav.lowaltitude.modules.device.domain.MqttConfiguration.Broker;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.LiveVideoDeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.MqttRepository;
import com.uav.lowaltitude.modules.device.infrastructure.VideoStatusRepository;
import com.uav.lowaltitude.modules.identity.application.AccessService;
import com.uav.lowaltitude.modules.identity.application.IdempotencyGuard;
import com.uav.lowaltitude.modules.identity.domain.UserType;
import com.uav.lowaltitude.platform.api.ApiException;
import com.uav.lowaltitude.platform.audit.AuditService;
import com.uav.lowaltitude.platform.security.UnitOperationsContext;
import com.uav.lowaltitude.platform.time.AppClock;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Changes only the telemetry association. Media and command bindings are outside this operation. */
@Service
public class VideoStatusBindingService {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");
    private final VideoStatusRepository bindings;
    private final DeviceRepository devices;
    private final LiveVideoDeviceRepository videos;
    private final MqttRepository mqtt;
    private final DeviceService catalog;
    private final DeviceAccessPolicy permissions;
    private final AccessService access;
    private final IdempotencyGuard idempotency;
    private final AppClock clock;
    private final AuditService audit;

    public VideoStatusBindingService(VideoStatusRepository bindings, DeviceRepository devices,
            LiveVideoDeviceRepository videos, MqttRepository mqtt, DeviceService catalog,
            DeviceAccessPolicy permissions, AccessService access, IdempotencyGuard idempotency,
            AppClock clock, AuditService audit) {
        this.bindings = bindings;
        this.devices = devices;
        this.videos = videos;
        this.mqtt = mqtt;
        this.catalog = catalog;
        this.permissions = permissions;
        this.access = access;
        this.idempotency = idempotency;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public DeviceDetail change(String id, long version, boolean bound, String brokerId, String edgeId,
                               String externalDeviceId, String key) {
        var actor = permissions.requireDevicesOperate();
        if (UnitOperationsContext.active() || UserType.forRole(actor.roleCode()) != UserType.BACKEND) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BACKEND_ACCESS_DENIED", "仅平台后台可维护光电状态绑定");
        }
        if (!validId(id, 36) || version < 0
                || (bound && (!validId(brokerId, 36) || !validId(edgeId, 64) || !validId(externalDeviceId, 32)))
                || (!bound && (brokerId != null || edgeId != null || externalDeviceId != null))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请检查设备版本和状态绑定编号");
        }

        var device = catalog.detail(id).device();
        String org = device.ownerOrgId();
        String district = device.districtId();
        if (blank(org) || blank(district)) throw unavailable();
        access.requireTuple(org, district);
        if (!id.equals(device.deviceId()) || !"eo".equals(device.deviceTypeCode())
                || !DeviceProtocolCodes.EO_VIDEO_ONLY_V1.equals(device.protocolCode())
                || !"live".equals(device.sourceMode()) || device.simulated()
                || (bound && !device.enabled()) || !videos.activeScope(org, district)) {
            throw unavailable();
        }
        idempotency.claim(key, "live-video.status-binding:" + id + ":" + version + ":" + bound
                + ":" + brokerId + ":" + edgeId + ":" + externalDeviceId);
        if (device.version() != version) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "设备已被修改，请刷新后重试");
        }
        if (bound) requireBroker(brokerId, org, district);

        long now = clock.nowMillis();
        try {
            if (!bindings.change(id, version, bound, brokerId, edgeId, externalDeviceId, org, district, now)) {
                throw conflict();
            }
        } catch (DataIntegrityViolationException ex) {
            throw conflict();
        }

        String message = bound ? "已添加光电只读状态绑定，等待设备上报" : "已解除光电只读状态绑定";
        devices.addEvent(UUID.randomUUID().toString(), id, bound ? "VIDEO_STATUS_BOUND" : "VIDEO_STATUS_UNBOUND",
                "INFO", message, now, false);
        audit.record(actor.userId(), actor.account(), bound ? "video_status_bind" : "video_status_unbind",
                "device", id, message, null);
        return catalog.detail(id);
    }

    private void requireBroker(String id, String org, String district) {
        // Lock the existing configuration only. Never probe the network or resolve a credential here.
        Broker broker = mqtt.broker(id, true);
        if (broker == null || !id.equals(broker.brokerId()) || !broker.enabled() || !"live".equals(broker.sourceMode())
                || !org.equals(broker.ownerOrgId()) || !district.equals(broker.districtId())
                || blank(broker.username()) || blank(broker.credentialRef()) || blank(broker.allowedCidrs())) {
            throw new ApiException(HttpStatus.CONFLICT, "VIDEO_STATUS_BROKER_UNAVAILABLE",
                    "请选择同单位、同区域且已启用、配置完整的真实消息服务");
        }
    }

    private static boolean validId(String value, int max) {
        return value != null && value.length() <= max && ID.matcher(value).matches() && !value.contains("..")
                && !value.matches("[0-9]+(?:[.][0-9]+){3}");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.CONFLICT, "VIDEO_STATUS_DEVICE_UNAVAILABLE",
                "请检查真实光电视频设备及所属单位和区域，停用设备仅可解绑");
    }

    private static ApiException conflict() {
        return new ApiException(HttpStatus.CONFLICT, "VIDEO_STATUS_BINDING_CONFLICT",
                "设备或状态绑定已变化，或上报身份已被占用。请刷新核对，已有绑定须先解除");
    }
}
