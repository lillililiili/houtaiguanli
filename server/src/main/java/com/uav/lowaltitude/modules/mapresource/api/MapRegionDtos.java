package com.uav.lowaltitude.modules.mapresource.api;

import com.fasterxml.jackson.databind.JsonNode;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class MapRegionDtos {
    private MapRegionDtos() {}

    public record Request(
            @NotNull JsonNode geojson,
            @NotBlank @Size(max = 500) String source,
            @NotBlank @Size(max = 1000) String sourceUrl,
            @NotBlank @Size(max = 100) String dataVersion,
            @Min(0) Integer expectedVersion,
            @Min(0) Integer expectedPackageVersion,
            String previewSha256) {}
}
