package com.uav.lowaltitude.modules.mapresource.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

class MapRegionValidationTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void rejectsConflictingTopLevelCityBeforeGeometryQuery() throws Exception {
        var maps =
                mock(
                        com.uav.lowaltitude.modules.mapresource.infrastructure.MapPackageRepository
                                .class);
        var regions =
                mock(
                        com.uav.lowaltitude.modules.mapresource.infrastructure.MapRegionRepository
                                .class);
        var pkg =
                mock(
                        com.uav.lowaltitude.modules.mapresource.infrastructure.MapPackageRepository
                                .PackageRow.class);
        when(maps.find("map", false)).thenReturn(pkg);
        when(pkg.cityCode()).thenReturn("370500");
        when(pkg.cityName()).thenReturn("东营市");
        var service =
                new MapRegionService(
                        maps,
                        regions,
                        mock(MapPackageAccessPolicy.class),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        json);
        var root =
                json.readTree(
                        "{\"type\":\"FeatureCollection\",\"city_code\":\"370100\",\"features\":[]}");
        var request =
                new com.uav.lowaltitude.modules.mapresource.api.MapRegionDtos.Request(
                        root, "source", "https://example.test", "v1", null, null, null);
        assertThatThrownBy(() -> service.preview("map", request)).hasMessageContaining("声明的城市");
        verifyNoInteractions(regions);
    }

    @Test
    void rejectsOpenRing() throws Exception {
        var g =
                json.readTree(
                        "{\"type\":\"Polygon\",\"coordinates\":[[[118,37],[119,37],[119,38],[118,38]]]}");
        assertThatThrownBy(() -> MapRegionService.validateGeometry(g)).hasMessageContaining("闭合");
    }

    @Test
    void rejectsOutOfRangeOrAltitudeCoordinates() throws Exception {
        var g =
                json.readTree(
                        "{\"type\":\"Polygon\",\"coordinates\":[[[181,37],[119,37],[119,38],[181,37]]]}");
        assertThatThrownBy(() -> MapRegionService.validateGeometry(g)).hasMessageContaining("经纬度");
        var z =
                json.readTree(
                        "{\"type\":\"Polygon\",\"coordinates\":[[[118,37,0],[119,37],[119,38],[118,37,0]]]}");
        assertThatThrownBy(() -> MapRegionService.validateGeometry(z)).hasMessageContaining("经纬度");
    }

    @Test
    void acceptsClosedPolygonAndMultiPolygon() throws Exception {
        var g =
                json.readTree(
                        "{\"type\":\"Polygon\",\"coordinates\":[[[118,37],[119,37],[119,38],[118,37]]]}");
        MapRegionService.validateGeometry(g);
        MapRegionService.validateGeometry(
                json.readTree(
                        "{\"type\":\"MultiPolygon\",\"coordinates\":["
                                + g.path("coordinates")
                                + "]}"));
    }
}
