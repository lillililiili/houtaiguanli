package com.uav.lowaltitude.modules.device.application;

import java.util.UUID;
import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;
import com.uav.lowaltitude.modules.device.api.VideoLocationController.Input;
import com.uav.lowaltitude.modules.device.application.DeviceService.DeviceDetail;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.LiveVideoDeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.VideoLocationRepository;
import com.uav.lowaltitude.modules.identity.application.AccessService;
import com.uav.lowaltitude.modules.identity.application.IdempotencyGuard;
import com.uav.lowaltitude.modules.identity.domain.UserType;
import com.uav.lowaltitude.platform.api.ApiException;
import com.uav.lowaltitude.platform.audit.AuditService;
import com.uav.lowaltitude.platform.geo.Wgs84Coordinates;
import com.uav.lowaltitude.platform.security.UnitOperationsContext;
import com.uav.lowaltitude.platform.time.AppClock;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VideoLocationService {
    private final VideoLocationRepository locations;
    private final DeviceRepository devices;
    private final LiveVideoDeviceRepository videos;
    private final DeviceService catalog;
    private final DeviceAccessPolicy permissions;
    private final AccessService access;
    private final IdempotencyGuard idempotency;
    private final AppClock clock;
    private final AuditService audit;

    public VideoLocationService(VideoLocationRepository locations, DeviceRepository devices,
            LiveVideoDeviceRepository videos, DeviceService catalog, DeviceAccessPolicy permissions,
            AccessService access, IdempotencyGuard idempotency, AppClock clock, AuditService audit) {
        this.locations = locations;
        this.devices = devices;
        this.videos = videos;
        this.catalog = catalog;
        this.permissions = permissions;
        this.access = access;
        this.idempotency = idempotency;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public DeviceDetail update(String id, Input input, String key) {
        var actor = permissions.requireDevicesOperate();
        if (UnitOperationsContext.active() || UserType.forRole(actor.roleCode()) != UserType.BACKEND) {
            throw new ApiException(HttpStatus.FORBIDDEN, "BACKEND_ACCESS_DENIED", "仅平台后台可维护光电视频设备安装位置");
        }
        validate(input);
        var device = catalog.detail(id).device();
        String org = device.ownerOrgId();
        String district = device.districtId();
        if (org == null || org.isBlank() || district == null || district.isBlank()) throw bad("缺少设备归属");
        access.requireTuple(org, district);
        if (!id.equals(device.deviceId()) || !"eo".equals(device.deviceTypeCode())
                || !DeviceProtocolCodes.EO_VIDEO_ONLY_V1.equals(device.protocolCode())
                || !"live".equals(device.sourceMode()) || device.simulated()
                || !videos.activeScope(org, district) || !devices.isDedicatedVideoSource(id)) {
            throw bad("请核对光电视频设备来源和单位、区域是否有效");
        }

        idempotency.claim(key, "live-video.location:" + id + ":" + input);
        long now = clock.nowMillis();
        if (device.version() != input.version() || locations.update(id, input, org, district, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "设备资料或归属已变化，请刷新后重试");
        }
        String message = input.clear() ? "已清空光电视频设备安装位置" : "已更新光电视频设备安装位置（WGS-84）";
        devices.addEvent(UUID.randomUUID().toString(), id, "CATALOG_UPDATED", "INFO", message, now, false);
        audit.record(actor.userId(), actor.account(), "live_video_device_location", "device", id,
                message + "，原版本 " + input.version(), null);
        return catalog.detail(id);
    }

    private static void validate(Input input) {
        if (input.version() < 0) throw bad("设备版本无效");
        try {
            Wgs84Coordinates.requirePoint(input.longitude(), input.latitude(), input.coordinateSystem());
        } catch (IllegalArgumentException e) {
            throw bad(e.getMessage());
        }
        if (input.clear() != (input.longitude() == null)) throw bad("清空位置须显式确认且经纬度为空");
        if (!input.clear() && (input.longitude().stripTrailingZeros().scale() > 7
                || input.latitude().stripTrailingZeros().scale() > 7)) throw bad("安装经纬度最多保留七位小数");
    }

    private static ApiException bad(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
