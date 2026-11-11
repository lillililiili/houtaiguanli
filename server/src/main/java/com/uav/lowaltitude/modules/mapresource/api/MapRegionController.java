package com.uav.lowaltitude.modules.mapresource.api;

import com.uav.lowaltitude.modules.mapresource.application.MapRegionService;
import com.uav.lowaltitude.platform.api.ApiResponse;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class MapRegionController {
    private final MapRegionService service;

    public MapRegionController(MapRegionService service) {
        this.service = service;
    }

    @GetMapping("/map-packages/{id}/regions")
    public ApiResponse<Map<String, Object>> get(@PathVariable String id) {
        return ApiResponse.ok(service.get(id));
    }

    @PostMapping("/map-packages/{id}/regions/preview")
    public ApiResponse<Map<String, Object>> preview(
            @PathVariable String id, @Valid @RequestBody MapRegionDtos.Request body) {
        return ApiResponse.ok(service.preview(id, body));
    }

    @PutMapping("/map-packages/{id}/regions")
    public ApiResponse<Map<String, Object>> save(
            @PathVariable String id,
            @Valid @RequestBody MapRegionDtos.Request body,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest request) {
        return ApiResponse.ok(
                service.save(
                        id, body, key, request.getRemoteAddr(), request.getHeader("User-Agent")));
    }

    @GetMapping("/airspaces/map-context")
    public ApiResponse<Map<String, Object>> context(
            @RequestParam("package_id") String id, @RequestParam long revision) {
        return ApiResponse.ok(service.context(id, revision));
    }
}
