package com.uav.lowaltitude.modules.device.application;

import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;
import com.uav.lowaltitude.modules.device.api.LiveVideoDeviceDtos.Input;
import com.uav.lowaltitude.modules.device.application.DeviceService.DeviceDetail;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.LiveVideoDeviceRepository;
import com.uav.lowaltitude.modules.identity.application.AccessService;
import com.uav.lowaltitude.modules.identity.application.IdempotencyGuard;
import com.uav.lowaltitude.platform.api.ApiException;
import com.uav.lowaltitude.platform.audit.AuditService;
import com.uav.lowaltitude.platform.time.AppClock;

/** Registers passive media sources; deliberately creates no adapter, heartbeat or EO control binding. */
@Service
public class LiveVideoDeviceService {
    private final LiveVideoDeviceRepository repository;
    private final DeviceRepository devices;
    private final DeviceService catalog;
    private final DeviceAccessPolicy permissions;
    private final AccessService access;
    private final IdempotencyGuard idempotency;
    private final RetiredDeviceNumbers retired;
    private final AppClock clock;
    private final AuditService audit;

    public LiveVideoDeviceService(LiveVideoDeviceRepository repository, DeviceRepository devices,
            DeviceService catalog, DeviceAccessPolicy permissions, AccessService access,
            IdempotencyGuard idempotency, RetiredDeviceNumbers retired, AppClock clock, AuditService audit) {
        this.repository=repository; this.devices=devices; this.catalog=catalog; this.permissions=permissions;
        this.access=access; this.idempotency=idempotency; this.retired=retired; this.clock=clock; this.audit=audit;
    }

    @Transactional
    public DeviceDetail create(Input input, String key) {
        var actor=permissions.requireDevicesOperate();
        Input p=normalized(input);
        requireScope(p);
        retired.reject(p.deviceNo());
        idempotency.claim(key,"live-video.create:"+p);
        String id=UUID.randomUUID().toString(); long now=clock.nowMillis();
        try { repository.insert(id,p,now); }
        catch (DataIntegrityViolationException ex) {
            throw new ApiException(HttpStatus.CONFLICT,"DEVICE_NO_CONFLICT","设备编号已存在，请检查设备台账");
        }
        devices.addEvent(UUID.randomUUID().toString(),id,"CATALOG_CREATED","INFO",
                "真实光电视频设备已登记，媒体尚需绑定；未采集设备健康或跟踪状态",now,false);
        audit.record(actor.userId(),actor.account(),"live_video_device_create","device",id,"登记真实光电设备（仅视频）",null);
        return catalog.detail(id);
    }

    @Transactional
    public DeviceDetail update(String id, Input input, String key) {
        var actor=permissions.requireDevicesOperate();
        var before=catalog.detail(id);
        if (!DeviceProtocolCodes.EO_VIDEO_ONLY_V1.equals(before.protocolCode()))
            throw bad("只能修改仅视频接入的光电设备");
        Input p=normalized(input);
        if (p.version()==null) throw bad("版本必填");
        if (!Objects.equals(before.device().deviceNo(),p.deviceNo())
                || !Objects.equals(before.device().ownerOrgId(),p.ownerOrgId())
                || !Objects.equals(before.device().districtId(),p.districtId()))
            throw bad("设备编号、来源和所属范围不可在此修改");
        requireScope(p);
        idempotency.claim(key,"live-video.update:"+id+":"+p);
        long now=clock.nowMillis();
        if (repository.update(id,p,now)!=1)
            throw new ApiException(HttpStatus.CONFLICT,"VERSION_CONFLICT","设备已被修改，请重新加载后保存");
        devices.addEvent(UUID.randomUUID().toString(),id,"CATALOG_UPDATED","INFO","光电视频设备资料已更新",now,false);
        audit.record(actor.userId(),actor.account(),"live_video_device_update","device",id,"更新光电视频设备资料",null);
        return catalog.detail(id);
    }

    private void requireScope(Input p) {
        access.requireTuple(p.ownerOrgId(),p.districtId());
        if (!repository.activeScope(p.ownerOrgId(),p.districtId())) throw bad("单位或区域不存在、已停用或已删除");
    }
    private static String clean(String value) { return value==null || value.isBlank()?null:value.trim(); }
    private static Input normalized(Input p) {
        return new Input(clean(p.deviceNo()),clean(p.name()),clean(p.vendor()),clean(p.model()),clean(p.address()),
                clean(p.ownerOrgId()),clean(p.districtId()),p.version());
    }
    private static ApiException bad(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_ERROR",message);
    }
}
