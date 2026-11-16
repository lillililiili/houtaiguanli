package com.uav.lowaltitude.modules.device.api;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import com.uav.lowaltitude.modules.device.application.LiveVideoDeviceService;
import com.uav.lowaltitude.modules.device.application.DeviceService.DeviceDetail;
import com.uav.lowaltitude.platform.api.ApiResponse;
import com.uav.lowaltitude.platform.security.BackendOnly;

@RestController
@BackendOnly
@RequestMapping("/api/v1/live-video-devices")
public class LiveVideoDeviceController {
    private final LiveVideoDeviceService service;

    public LiveVideoDeviceController(LiveVideoDeviceService service) { this.service = service; }

    @PostMapping
    public ApiResponse<DeviceDetail> create(@Valid @RequestBody LiveVideoDeviceDtos.Input input,
            @RequestHeader(value="Idempotency-Key", required=false) String key) {
        return ApiResponse.ok(service.create(input, key));
    }

    @PutMapping("/{id}")
    public ApiResponse<DeviceDetail> update(@PathVariable String id,
            @Valid @RequestBody LiveVideoDeviceDtos.Input input,
            @RequestHeader(value="Idempotency-Key", required=false) String key) {
        return ApiResponse.ok(service.update(id, input, key));
    }
}
