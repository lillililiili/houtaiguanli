package com.uav.lowaltitude.modules.mapresource.infrastructure;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class MapRegionRepository {
    private final JdbcTemplate jdbc;

    public MapRegionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> latest(String id) {
        var rows =
                jdbc.queryForList(
                        "SELECT * FROM map_region_config WHERE package_id=? ORDER BY config_version"
                            + " DESC FETCH FIRST 1 ROW ONLY",
                        id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void insert(
            String id,
            int version,
            String source,
            String url,
            String dataVersion,
            String hash,
            String geojson,
            String summary,
            String actor,
            long at) {
        jdbc.update(
                "INSERT INTO map_region_config"
                    + " (package_id,config_version,source,source_url,data_version,sha256,geojson_text,summary_json,created_by,created_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?)",
                id,
                version,
                source,
                url,
                dataVersion,
                hash,
                geojson,
                summary,
                actor,
                at);
    }

    /**
     * Validation and intersection are always executed by PostGIS; unsupported databases fail
     * closed.
     */
    public Map<String, Object> geometry(String geometry, List<Double> bounds) {
        Boolean supported =
                jdbc.execute(
                        (org.springframework.jdbc.core.ConnectionCallback<Boolean>)
                                connection ->
                                        "PostgreSQL"
                                                .equals(
                                                        connection
                                                                .getMetaData()
                                                                .getDatabaseProductName()));
        if (!Boolean.TRUE.equals(supported))
            throw new com.uav.lowaltitude.platform.api.ApiException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "MAP_GEOMETRY_UNAVAILABLE",
                    "区县边界校验需要PostGIS，当前环境不可用");
        return jdbc.queryForMap(
                """
WITH input AS (SELECT ST_SetSRID(ST_GeomFromGeoJSON(?),4326) g,
    ST_MakeEnvelope(?,?,?,?,4326) b), checked AS (
    SELECT g,b,ST_IsValid(g) AND NOT ST_IsEmpty(g) AND ST_Area(g)>0 valid FROM input),
clipped AS (SELECT *,CASE WHEN valid THEN ST_Intersection(g,b) END c FROM checked)
SELECT valid, CASE WHEN NOT valid THEN 'INVALID'
    WHEN ST_IsEmpty(c) OR ST_Area(c)=0 THEN 'OUTSIDE'
    WHEN ST_Covers(b,g) THEN 'FULL' ELSE 'PARTIAL' END coverage,
    ST_XMin(Box3D(g)) west,ST_YMin(Box3D(g)) south,
    ST_XMax(Box3D(g)) east,ST_YMax(Box3D(g)) north,
    ST_XMin(Box3D(c)) visible_west,ST_YMin(Box3D(c)) visible_south,
    ST_XMax(Box3D(c)) visible_east,ST_YMax(Box3D(c)) visible_north FROM clipped
""",
                geometry,
                bounds.get(0),
                bounds.get(1),
                bounds.get(2),
                bounds.get(3));
    }
}
