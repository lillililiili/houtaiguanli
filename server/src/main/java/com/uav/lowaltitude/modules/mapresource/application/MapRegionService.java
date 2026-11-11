package com.uav.lowaltitude.modules.mapresource.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.uav.lowaltitude.modules.identity.application.AccessControlService;
import com.uav.lowaltitude.modules.identity.application.IdempotencyGuard;
import com.uav.lowaltitude.modules.identity.domain.PermissionCode;
import com.uav.lowaltitude.modules.mapresource.api.MapRegionDtos.Request;
import com.uav.lowaltitude.modules.mapresource.infrastructure.MapPackageRepository;
import com.uav.lowaltitude.modules.mapresource.infrastructure.MapPackageRepository.PackageRow;
import com.uav.lowaltitude.modules.mapresource.infrastructure.MapRegionRepository;
import com.uav.lowaltitude.platform.api.ApiException;
import com.uav.lowaltitude.platform.audit.AuditService;
import com.uav.lowaltitude.platform.config.MapPackageProperties;
import com.uav.lowaltitude.platform.geo.Wgs84;
import com.uav.lowaltitude.platform.security.AuthContext;
import com.uav.lowaltitude.platform.time.AppClock;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class MapRegionService {
    private final MapPackageRepository maps;
    private final MapRegionRepository regions;
    private final MapPackageAccessPolicy access;
    private final AccessControlService businessAccess;
    private final MapPackageService mapService;
    private final MapPackageProperties properties;
    private final IdempotencyGuard idempotency;
    private final AuditService audit;
    private final AppClock clock;
    private final ObjectMapper json;

    public MapRegionService(
            MapPackageRepository maps,
            MapRegionRepository regions,
            MapPackageAccessPolicy access,
            AccessControlService businessAccess,
            MapPackageService mapService,
            MapPackageProperties properties,
            IdempotencyGuard idempotency,
            AuditService audit,
            AppClock clock,
            ObjectMapper json) {
        this.maps = maps;
        this.regions = regions;
        this.access = access;
        this.businessAccess = businessAccess;
        this.mapService = mapService;
        this.properties = properties;
        this.idempotency = idempotency;
        this.audit = audit;
        this.clock = clock;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(String id) {
        access.requireRead();
        return summary(find(id, false));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> preview(String id, Request request) {
        access.requireUpload();
        return validate(find(id, false), request);
    }

    @Transactional
    public Map<String, Object> save(
            String id, Request request, String key, String ip, String agent) {
        access.requireUpload();
        // Keep the same runtime -> package lock order as map activation/deletion.
        var runtime = maps.runtime(true);
        var pkg = find(id, true);
        var current = regions.latest(id);
        int version = current == null ? 0 : ((Number) current.get("config_version")).intValue();
        if (request.expectedVersion() == null
                || request.expectedPackageVersion() == null
                || request.expectedVersion() != version
                || request.expectedPackageVersion() != pkg.version())
            fail(HttpStatus.CONFLICT, "VERSION_CONFLICT", "地图或区县配置已变化，请重新预览");
        var result = validate(pkg, request);
        if (!Objects.equals(request.previewSha256(), result.get("sha256")))
            fail(HttpStatus.CONFLICT, "MAP_REGIONS_PREVIEW_CHANGED", "资料或预览已变化，请重新预览");
        idempotency.claim(
                key,
                "map-regions:"
                        + id
                        + ":"
                        + version
                        + ":"
                        + pkg.version()
                        + ":"
                        + result.get("sha256"));
        result.put("config_version", version + 1);
        var actor = AuthContext.require();
        regions.insert(
                id,
                version + 1,
                request.source().trim(),
                request.sourceUrl().trim(),
                request.dataVersion().trim(),
                (String) result.get("sha256"),
                request.geojson().toString(),
                encode(result),
                actor.userId(),
                clock.nowMillis());
        if (id.equals(runtime.activePackageId())) mapService.refreshRegionRuntime(runtime, pkg);
        audit.record(
                actor.userId(),
                actor.account(),
                actor.roleCode(),
                "maps",
                "map_regions_saved",
                "map_package",
                id,
                "config_version="
                        + (version + 1)
                        + "; sha256="
                        + result.get("sha256")
                        + "; source="
                        + request.source().trim(),
                "SUCCESS",
                ip == null ? "" : ip,
                agent == null ? "" : agent);
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> context(String id, long revision) {
        businessAccess.require(PermissionCode.AIRSPACE_READ);
        var runtime = maps.runtime(false);
        if (!Objects.equals(id, runtime.activePackageId()) || revision != runtime.revision())
            fail(HttpStatus.CONFLICT, "MAP_CONTEXT_CHANGED", "当前地图已变化，请重新加载地图上下文");
        var pkg = find(id, false);
        var result = summary(pkg);
        result.put("runtime", Map.of("package_id", id, "revision", revision));
        result.put("city", Map.of("code", pkg.cityCode(), "name", pkg.cityName()));
        result.put("bounds", bounds(pkg));
        boolean available = properties.getBusinessCityCode().equals(pkg.cityCode());
        result.put("business_available", available);
        result.put("business_unavailable_reason", available ? null : "当前地图城市尚未接入业务数据");
        result.put(
                "districts",
                districts(result).stream()
                        .filter(d -> !"OUTSIDE".equals(d.get("coverage")))
                        .toList());
        return result;
    }

    /**
     * Called within the airspace list transaction, keeping count/list and map context on one
     * snapshot.
     */
    public SpatialFilter filter(String id, String revision, String code) {
        long rev;
        try {
            rev = Long.parseLong(revision);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "地图修订号无效");
        }
        var ctx = context(id, rev);
        if (!Boolean.TRUE.equals(ctx.get("business_available")))
            fail(HttpStatus.CONFLICT, "MAP_BUSINESS_UNAVAILABLE", "当前地图城市尚未接入业务数据");
        String geometry = null;
        if (code != null) {
            if (!"READY".equals(ctx.get("state")))
                fail(HttpStatus.CONFLICT, "MAP_REGIONS_MISSING", "当前地图未配置区县资料");
            if (districts(ctx).stream().noneMatch(d -> code.equals(d.get("district_code"))))
                fail(HttpStatus.BAD_REQUEST, "MAP_DISTRICT_UNAVAILABLE", "所选区县不在当前地图覆盖范围");
            var stored = read((String) regions.latest(id).get("geojson_text"));
            for (var feature : stored.path("features"))
                if (code.equals(feature.path("properties").path("district_code").asText()))
                    geometry = feature.path("geometry").toString();
        }
        return new SpatialFilter(
                bounds(find(id, false)), geometry, clock.now().atOffset(java.time.ZoneOffset.UTC));
    }

    public record SpatialFilter(
            List<Double> bounds, String geometry, java.time.OffsetDateTime at) {}

    private Map<String, Object> summary(PackageRow pkg) {
        var saved = regions.latest(pkg.packageId());
        Map<String, Object> result =
                saved == null
                        ? new LinkedHashMap<>()
                        : json.convertValue(
                                read((String) saved.get("summary_json")),
                                new com.fasterxml.jackson.core.type.TypeReference<
                                        LinkedHashMap<String, Object>>() {});
        if (saved == null) {
            result.put("package_id", pkg.packageId());
            result.put("config_version", 0);
            result.put("state", "MISSING");
            result.put("source", null);
            result.put("source_url", null);
            result.put("data_version", null);
            result.put("sha256", null);
            result.put("district_count", 0);
            result.put("covered_count", 0);
            result.put("coverage_kind", "NONE");
            result.put("districts", List.of());
        }
        result.put("expected_package_version", pkg.version());
        return result;
    }

    private Map<String, Object> validate(PackageRow pkg, Request req) {
        if (req == null
                || blank(req.source(), 500)
                || blank(req.sourceUrl(), 1000)
                || blank(req.dataVersion(), 100)) invalid("请填写区划来源、来源地址和资料版本");
        var root = req.geojson();
        if (root == null
                || !root.isObject()
                || !"FeatureCollection".equals(root.path("type").asText())
                || !Wgs84.supportsGeoJson(root)) invalid("须上传 WGS84 GeoJSON FeatureCollection");
        if ((root.has("city_code") && !pkg.cityCode().equals(root.path("city_code").asText()))
                || (root.has("city_name")
                        && !pkg.cityName().equals(root.path("city_name").asText()))) {
            invalid("区划文件声明的城市与地图不一致");
        }
        if (root.toString().getBytes(StandardCharsets.UTF_8).length > 10 * 1024 * 1024)
            invalid("区划文件不得超过10MB");
        var features = root.path("features");
        if (!features.isArray() || features.isEmpty() || features.size() > 200)
            invalid("区划要素数量须为1至200");
        Set<String> codes = new HashSet<>();
        List<Map<String, Object>> districts = new ArrayList<>();
        int covered = 0;
        for (var feature : features) {
            var props = feature.path("properties");
            var geom = feature.path("geometry");
            String code = props.path("district_code").asText(),
                    name = props.path("name").asText(),
                    city = props.path("city_code").asText();
            if (!"Feature".equals(feature.path("type").asText())
                    || !Wgs84.supportsGeoJson(feature)
                    || !Wgs84.supportsGeoJson(props)
                    || !Wgs84.supportsGeoJson(geom)) invalid("区划要素坐标声明无效");
            if (!code.matches("[0-9]{6}")
                    || code.endsWith("00")
                    || !city.matches("[0-9]{6}")
                    || !code.startsWith(city.substring(0, 4))
                    || !city.equals(pkg.cityCode())
                    || !codes.add(code)
                    || blank(name, 100)) invalid("区县编码须唯一且所属城市须与地图一致");
            validateGeometry(geom);
            var fact = regions.geometry(geom.toString(), bounds(pkg));
            if (!Boolean.TRUE.equals(fact.get("valid"))) invalid("区县边界无效、自相交或没有有效面积：" + code);
            String coverage = (String) fact.get("coverage");
            if (!"OUTSIDE".equals(coverage)) covered++;
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("district_code", code);
            d.put("name", name);
            d.put("city_code", city);
            d.put("coverage", coverage);
            d.put("bounds", box(fact, ""));
            d.put("visible_bounds", "OUTSIDE".equals(coverage) ? null : box(fact, "visible_"));
            districts.add(d);
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("package_id", pkg.packageId());
        result.put("expected_package_version", pkg.version());
        var existing = regions.latest(pkg.packageId());
        result.put("config_version", existing == null ? 0 : existing.get("config_version"));
        result.put("state", "READY");
        result.put("source", req.source().trim());
        result.put("source_url", req.sourceUrl().trim());
        result.put("data_version", req.dataVersion().trim());
        result.put(
                "sha256",
                hash(
                        pkg.packageId()
                                + ":"
                                + pkg.version()
                                + ":"
                                + encode(
                                        List.of(
                                                root,
                                                req.source().trim(),
                                                req.sourceUrl().trim(),
                                                req.dataVersion().trim()))));
        result.put("district_count", districts.size());
        result.put("covered_count", covered);
        result.put(
                "coverage_kind",
                covered == 0
                        ? "NONE"
                        : districts.stream().allMatch(d -> "FULL".equals(d.get("coverage")))
                                ? "FULL"
                                : "PARTIAL");
        result.put("districts", districts);
        return result;
    }

    static void validateGeometry(JsonNode geom) {
        String type = geom.path("type").asText();
        var coords = geom.path("coordinates");
        if (!coords.isArray() || coords.isEmpty()) invalid("缺少区县边界坐标");
        if ("Polygon".equals(type)) polygon(coords);
        else if ("MultiPolygon".equals(type)) {
            for (var p : coords) polygon(p);
        } else invalid("区县边界仅支持Polygon或MultiPolygon");
    }

    private static void polygon(JsonNode polygon) {
        if (!polygon.isArray() || polygon.isEmpty()) invalid("多边形无有效边界");
        for (var ring : polygon) {
            if (!ring.isArray() || ring.size() < 4) invalid("边界环至少需要四个坐标");
            for (var point : ring)
                if (!point.isArray()
                        || point.size() != 2
                        || !point.get(0).isNumber()
                        || !point.get(1).isNumber()
                        || !Double.isFinite(point.get(0).asDouble())
                        || !Double.isFinite(point.get(1).asDouble())
                        || Math.abs(point.get(0).asDouble()) > 180
                        || Math.abs(point.get(1).asDouble()) > 90) invalid("WGS84经纬度无效");
            var first = ring.get(0);
            var last = ring.get(ring.size() - 1);
            if (first.get(0).asDouble() != last.get(0).asDouble()
                    || first.get(1).asDouble() != last.get(1).asDouble()) invalid("区县边界环必须闭合");
        }
    }

    private PackageRow find(String id, boolean lock) {
        var p = maps.find(id, lock);
        if (p == null || "DELETED".equals(p.status()))
            fail(HttpStatus.NOT_FOUND, "MAP_PACKAGE_NOT_FOUND", "地图包不存在");
        return p;
    }

    private static List<Double> bounds(PackageRow p) {
        return List.of(p.boundsWest(), p.boundsSouth(), p.boundsEast(), p.boundsNorth());
    }

    private static List<Double> box(Map<String, Object> f, String prefix) {
        return List.of(
                ((Number) f.get(prefix + "west")).doubleValue(),
                ((Number) f.get(prefix + "south")).doubleValue(),
                ((Number) f.get(prefix + "east")).doubleValue(),
                ((Number) f.get(prefix + "north")).doubleValue());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> districts(Map<String, Object> ctx) {
        return (List<Map<String, Object>>) ctx.get("districts");
    }

    private JsonNode read(String value) {
        try {
            return json.readTree(value);
        } catch (Exception e) {
            throw new IllegalStateException("Invalid stored map regions", e);
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean blank(String value, int max) {
        return value == null || value.isBlank() || value.length() > max;
    }

    private static void invalid(String message) {
        fail(HttpStatus.BAD_REQUEST, "MAP_REGIONS_INVALID", message);
    }

    private static void fail(HttpStatus status, String code, String message) {
        throw new ApiException(status, code, message);
    }
}
