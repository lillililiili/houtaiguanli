package com.uav.lowaltitude.modules.device.api;

import java.math.BigDecimal;
import java.util.Set;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.uav.lowaltitude.modules.device.application.DeviceService.DeviceDetail;
import com.uav.lowaltitude.modules.device.application.VideoLocationService;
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
public class VideoLocationController {
    private final VideoLocationService service;

    public VideoLocationController(VideoLocationService service) { this.service = service; }

    @PutMapping("/{id}/location")
    public ApiResponse<DeviceDetail> update(@PathVariable String id, @RequestBody Input input,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return ApiResponse.ok(service.update(id, input, key));
    }

    public record Input(long version, BigDecimal longitude, BigDecimal latitude, String coordinateSystem, boolean clear) {
        private static final Set<String> FIELDS = Set.of("version", "longitude", "latitude", "coordinate_system", "clear");

        // Missing fields and coerced values must never clear a position or silently change the expected version.
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Input fromJson(JsonNode body) {
            body.fieldNames().forEachRemaining(name -> {
                if (!FIELDS.contains(name)) throw new IllegalArgumentException("安装位置不能包含其他设备配置");
            });
            JsonNode version = body.path("version");
            JsonNode longitude = body.path("longitude");
            JsonNode latitude = body.path("latitude");
            JsonNode system = body.path("coordinate_system");
            boolean clear = body.path("clear").booleanValue();
            if (!version.isIntegralNumber() || !version.canConvertToLong()
                    || (body.has("clear") && !body.get("clear").isBoolean())
                    || (body.hasNonNull("coordinate_system") && !system.isTextual())
                    || (clear ? !longitude.isNull() || !latitude.isNull() : !longitude.isNumber() || !latitude.isNumber())) {
                throw new IllegalArgumentException("请检查设备版本、安装经纬度和清空标记");
            }
            return new Input(version.longValue(), clear ? null : longitude.decimalValue(),
                    clear ? null : latitude.decimalValue(), system.textValue(), clear);
        }
    }
}
