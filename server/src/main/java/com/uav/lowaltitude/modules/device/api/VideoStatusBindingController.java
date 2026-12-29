package com.uav.lowaltitude.modules.device.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.uav.lowaltitude.modules.device.application.DeviceService.DeviceDetail;
import com.uav.lowaltitude.modules.device.application.VideoStatusBindingService;
import com.uav.lowaltitude.platform.api.ApiResponse;
import com.uav.lowaltitude.platform.security.BackendOnly;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@BackendOnly
@RequestMapping("/api/v1/live-video-devices")
public class VideoStatusBindingController {
    private final VideoStatusBindingService service;

    public VideoStatusBindingController(VideoStatusBindingService service) {
        this.service = service;
    }

    @PutMapping("/{id}/status-binding")
    public ApiResponse<DeviceDetail> change(@PathVariable String id, @RequestBody Input input,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return ApiResponse.ok(service.change(id, input.version(), input.bound(), input.brokerId(),
                input.edgeId(), input.externalDeviceId(), key));
    }

    public record Input(long version, boolean bound, String brokerId, String edgeId, String externalDeviceId) {
        // Reject omitted or coerced flags and versions. In particular, a missing flag must never unbind.
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Input fromJson(JsonNode body) {
            JsonNode version = body.path("version");
            JsonNode bound = body.path("bound");
            if (!version.isIntegralNumber() || !version.canConvertToLong() || !bound.isBoolean()
                    || body.size() != (bound.booleanValue() ? 5 : 2)
                    || (bound.booleanValue() && (!body.path("broker_id").isTextual()
                        || !body.path("edge_id").isTextual() || !body.path("external_device_id").isTextual()))) {
                throw new IllegalArgumentException("状态绑定参数格式无效");
            }
            return new Input(version.longValue(), bound.booleanValue(), body.path("broker_id").textValue(),
                    body.path("edge_id").textValue(), body.path("external_device_id").textValue());
        }
    }
}
