package com.uav.lowaltitude.modules.mapresource.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.uav.lowaltitude.modules.airspace.infrastructure.AirspaceReadRepository;
import com.uav.lowaltitude.modules.airspace.infrastructure.AirspaceReadRepository.AirspaceQuery;
import com.uav.lowaltitude.modules.identity.application.*;
import com.uav.lowaltitude.modules.identity.domain.*;
import com.uav.lowaltitude.modules.mapresource.api.MapRegionDtos.Request;
import com.uav.lowaltitude.modules.mapresource.infrastructure.*;
import com.uav.lowaltitude.platform.audit.AuditService;
import com.uav.lowaltitude.platform.config.MapPackageProperties;
import com.uav.lowaltitude.platform.database.MigrationLineage;
import com.uav.lowaltitude.platform.security.*;
import com.uav.lowaltitude.platform.time.AppClock;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.*;

@EnabledIfEnvironmentVariable(named = "POSTGRES_TEST_URL", matches = ".+")
class MapRegionPostgresTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void isolatedMigrationGeometryVersioningAndAirspaceIntersection() throws Exception {
        String schema = "map_regions_" + UUID.randomUUID().toString().replace("-", "");
        String url = System.getenv("POSTGRES_TEST_URL");
        if (!url.contains("35439/map_regions_test"))
            throw new IllegalStateException(
                    "This test uses only the isolated map_regions_test database on port 35439");
        var rootDs =
                new DriverManagerDataSource(
                        url,
                        System.getenv("POSTGRES_TEST_USER"),
                        System.getenv("POSTGRES_TEST_PASSWORD"));
        var root = new JdbcTemplate(rootDs);
        root.execute("CREATE SCHEMA " + schema);
        try {
            var cfg =
                    Flyway.configure()
                            .dataSource(rootDs)
                            .schemas(schema)
                            .defaultSchema(schema)
                            .locations("classpath:db/migration", "classpath:db/postgresql");
            MigrationLineage.configure(cfg);
            cfg.load().migrate();
            var ds =
                    new DriverManagerDataSource(
                            url + "?currentSchema=" + schema + ",public",
                            System.getenv("POSTGRES_TEST_USER"),
                            System.getenv("POSTGRES_TEST_PASSWORD"));
            var jdbc = new JdbcTemplate(ds);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            jdbc.update(
                    "INSERT INTO app_user(user_id,account,name,role_code,password_hash,status)"
                            + " VALUES ('map-test','map-test','Map"
                            + " Test','ROLE-ADMIN','test-only','ACTIVE')");
            var maps = new MapPackageRepository(jdbc);
            var regions = new MapRegionRepository(jdbc);
            maps.insert(
                    new MapPackageRepository.PackageRow(
                            "map-one",
                            "Map",
                            "370500",
                            "东营",
                            "v1",
                            "WGS84",
                            "test.zip",
                            "packages/test",
                            "a".repeat(64),
                            "b".repeat(64),
                            100,
                            3,
                            118,
                            37,
                            119,
                            38,
                            1,
                            2,
                            3,
                            "{}",
                            "VALIDATED",
                            "ok",
                            "map-test",
                            "Map Test",
                            1,
                            null,
                            null,
                            null,
                            0));
            var props = new MapPackageProperties();
            var access = mock(MapPackageAccessPolicy.class);
            var business = mock(AccessControlService.class);
            var idem = mock(IdempotencyGuard.class);
            var audit = mock(AuditService.class);
            var storage = mock(MapPackageStorage.class);
            when(storage.readRuntimeConfig()).thenReturn(Optional.empty());
            var clock = new AppClock();
            var manager = new DataSourceTransactionManager(ds);
            var mapService =
                    new MapPackageService(
                            maps,
                            storage,
                            mock(MapPackageValidator.class),
                            access,
                            idem,
                            audit,
                            props,
                            clock,
                            json,
                            manager);
            var service =
                    new MapRegionService(
                            maps,
                            regions,
                            access,
                            business,
                            mapService,
                            props,
                            idem,
                            audit,
                            clock,
                            json);
            AuthContext.set(
                    new AuthUser(
                            "map-test", "map-test", "Map Test", "ROLE-ADMIN", 0, false, "ALL"));
            assertThat(service.get("map-one")).containsEntry("state", "MISSING");
            Request req =
                    request(
                            "[[118.2,37.2],[118.8,37.2],[118.8,37.8],[118.2,37.8],[118.2,37.2]]",
                            null,
                            0,
                            0);
            var preview = service.preview("map-one", req);
            assertThat(preview)
                    .containsEntry("covered_count", 1)
                    .containsEntry("coverage_kind", "FULL");
            assertThat(regions.latest("map-one")).isNull();
            String hash = (String) preview.get("sha256");
            var changedSource =
                    new Request(
                            req.geojson(),
                            "changed source",
                            req.sourceUrl(),
                            req.dataVersion(),
                            0,
                            0,
                            hash);
            assertThatThrownBy(
                            () ->
                                    tx.execute(
                                            s ->
                                                    service.save(
                                                            "map-one",
                                                            changedSource,
                                                            "changed-hash",
                                                            "",
                                                            "")))
                    .hasMessageContaining("预览已变化");
            var save =
                    request(
                            "[[118.2,37.2],[118.8,37.2],[118.8,37.8],[118.2,37.8],[118.2,37.2]]",
                            hash,
                            0,
                            0);
            tx.execute(s -> service.save("map-one", save, "test-key-one", "", ""));
            assertThat(service.get("map-one")).containsEntry("config_version", 1);
            assertThat(maps.runtime(false).activePackageId()).isNull();
            assertThatThrownBy(
                            () ->
                                    tx.execute(
                                            s ->
                                                    service.save(
                                                            "map-one",
                                                            save,
                                                            "test-key-old",
                                                            "",
                                                            "")))
                    .hasMessageContaining("已变化");
            assertThatThrownBy(() -> jdbc.update("UPDATE map_region_config SET source='changed'"))
                    .hasMessageContaining("immutable");
            // A bbox overlap in an empty polygon hole is not map coverage.
            var hole =
                    json.readTree(
                            "{\"type\":\"Polygon\",\"coordinates\":[[[117,36],[120,36],[120,39],[117,39],[117,36]],[[117.5,36.5],[117.5,38.5],[119.5,38.5],[119.5,36.5],[117.5,36.5]]]}");
            assertThat(regions.geometry(hole.toString(), List.of(118d, 37d, 119d, 38d)))
                    .containsEntry("coverage", "OUTSIDE");
            var invalid = request("[[118,37],[119,38],[118,38],[119,37],[118,37]]", null, 1, 0);
            assertThatThrownBy(() -> service.preview("map-one", invalid))
                    .hasMessageContaining("边界无效");
            jdbc.update(
                    "UPDATE map_package SET status='ACTIVE',version=1 WHERE package_id='map-one'");
            jdbc.update(
                    "UPDATE map_runtime_config SET active_package_id='map-one',revision=10 WHERE"
                            + " config_id='global'");
            assertThat(service.context("map-one", 10)).containsEntry("business_available", true);
            assertThatThrownBy(() -> service.context("map-one", 9)).hasMessageContaining("已变化");
            var updated =
                    request(
                            "[[118.2,37.2],[118.8,37.2],[118.8,37.8],[118.2,37.8],[118.2,37.2]]",
                            null,
                            1,
                            1);
            String updatedHash = (String) service.preview("map-one", updated).get("sha256");
            tx.execute(
                    s ->
                            service.save(
                                    "map-one",
                                    new Request(
                                            updated.geojson(),
                                            updated.source(),
                                            updated.sourceUrl(),
                                            updated.dataVersion(),
                                            1,
                                            1,
                                            updatedHash),
                                    "test-key-two",
                                    "",
                                    ""));
            assertThat(maps.runtime(false).revision()).isGreaterThan(10);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM map_region_config", Integer.class))
                    .isEqualTo(2);
            verify(storage).writeRuntimeConfig(any(byte[].class));
            verify(audit, times(2))
                    .record(
                            anyString(),
                            anyString(),
                            anyString(),
                            eq("maps"),
                            eq("map_regions_saved"),
                            anyString(),
                            anyString(),
                            anyString(),
                            eq("SUCCESS"),
                            anyString(),
                            anyString());
            // Same SQL predicates drive pagination totals and rows, and retain original assignment
            // scope.
            jdbc.update(
                    "INSERT INTO"
                            + " app_org(org_id,org_code,name,enabled,created_at,updated_at,version)"
                            + " VALUES ('org-map','ORG-MAP','Org',true,0,0,0)");
            jdbc.update(
                    "INSERT INTO"
                        + " app_district(district_id,district_code,name,enabled,created_at,updated_at,version)"
                        + " VALUES ('district-map','MAP-D','District',true,0,0,0)");
            airspace(
                    jdbc,
                    "inside",
                    "POLYGON((118.3 37.3,118.4 37.3,118.4 37.4,118.3 37.4,118.3 37.3))");
            airspace(
                    jdbc,
                    "outside",
                    "POLYGON((118.9 37.9,119.1 37.9,119.1 38.1,118.9 38.1,118.9 37.9))");
            var repository = new AirspaceReadRepository(jdbc, ds);
            var filter =
                    service.filter(
                            "map-one", Long.toString(maps.runtime(false).revision()), "370502");
            var query =
                    new AirspaceQuery(null, null, null, null, OffsetDateTime.now(), null, filter);
            var all = new AccessDecision("map-test", ScopeMode.ALL);
            assertThat(repository.countAirspaces(query, all)).isEqualTo(1);
            var holeFilter =
                    new MapRegionService.SpatialFilter(
                            List.of(118d, 37d, 119d, 38d), hole.toString(), filter.at());
            var holeQuery =
                    new AirspaceQuery(
                            null, null, null, null, OffsetDateTime.now(), null, holeFilter);
            assertThat(repository.countAirspaces(holeQuery, all)).isZero();
            assertThat(repository.listAirspaces(holeQuery, all, 0, 20)).isEmpty();
            assertThat(repository.listAirspaces(query, all, 0, 20))
                    .extracting(r -> r.airspaceId())
                    .containsExactly("inside");
            assertThat(
                            repository.countAirspaces(
                                    query, new AccessDecision("map-test", ScopeMode.ASSIGNED)))
                    .isZero();
            assertUpcomingChanges(jdbc, repository, filter, all);
            props.setBusinessCityCode("370100");
            assertThat(service.context("map-one", maps.runtime(false).revision()))
                    .containsEntry("business_available", false);
            assertThatThrownBy(
                            () ->
                                    service.filter(
                                            "map-one",
                                            Long.toString(maps.runtime(false).revision()),
                                            null))
                    .hasMessageContaining("尚未接入");
            cfg.load().validate();
        } finally {
            AuthContext.clear();
            root.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private void assertUpcomingChanges(
            JdbcTemplate jdbc,
            AirspaceReadRepository repository,
            MapRegionService.SpatialFilter filter,
            AccessDecision all) {
        var at = filter.at().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        filter = new MapRegionService.SpatialFilter(filter.bounds(), filter.geometry(), at);
        String inside = "POLYGON((118.3 37.3,118.4 37.3,118.4 37.4,118.3 37.4,118.3 37.3))";
        String outside = "POLYGON((118.9 37.9,119.1 37.9,119.1 38.1,118.9 38.1,118.9 37.9))";
        jdbc.update(
                "UPDATE airspace_version SET valid_to=? WHERE airspace_id='outside'",
                at.plusMinutes(20));
        addVersion(jdbc, "outside", 2, inside, at.plusMinutes(20), null);
        // An old in-bounds version must not pull the currently out-of-bounds airspace into the
        // page.
        addVersion(jdbc, "outside", 3, inside, at.minusHours(3), at.minusHours(2));
        airspaceRoot(jdbc, "queued");
        addVersion(jdbc, "queued", 1, outside, at.plusMinutes(1), at.plusMinutes(2));
        addVersion(jdbc, "queued", 2, inside, at.plusMinutes(3), null);
        airspaceRoot(jdbc, "future");
        addVersion(jdbc, "future", 1, inside, at.plusMinutes(5), null);
        var query = new AirspaceQuery(null, null, null, null, null, null, filter);
        assertThat(repository.countAirspaces(query, all)).isEqualTo(2);
        assertThat(repository.listAirspaces(query, all, 0, 20))
                .extracting(r -> r.airspaceId())
                .containsExactlyInAnyOrder("inside", "future");
        assertThat(repository.effectiveVersions("future", at, all)).isEmpty();
        // The nearest future queued version is outside, but the later entry still schedules
        // refresh.
        assertThat(repository.nextMapChange(query, all).toInstant())
                .isEqualTo(at.plusMinutes(3).toInstant());
        var unassigned = new AccessDecision("map-test", ScopeMode.ASSIGNED);
        assertThat(repository.nextMapChange(query, unassigned)).isNull();
        var laterFilter =
                new MapRegionService.SpatialFilter(
                        filter.bounds(), filter.geometry(), at.plusMinutes(4));
        var laterQuery = new AirspaceQuery(null, null, null, null, null, null, laterFilter);
        assertThat(repository.listAirspaces(laterQuery, all, 0, 20))
                .extracting(r -> r.airspaceId())
                .containsExactlyInAnyOrder("inside", "future", "queued");
        assertThat(repository.nextMapChange(laterQuery, all).toInstant())
                .isEqualTo(at.plusMinutes(5).toInstant());
        var outsideOnly = new AirspaceQuery(null, null, null, null, null, "outside", filter);
        assertThat(repository.countAirspaces(outsideOnly, all)).isZero();
        assertThat(repository.nextMapChange(outsideOnly, all).toInstant())
                .isEqualTo(at.plusMinutes(20).toInstant());
        // A currently in-bounds version ending is a refresh boundary too.
        jdbc.update(
                "UPDATE airspace_version SET valid_to=? WHERE airspace_id='inside'",
                at.plusSeconds(30));
        assertThat(repository.nextMapChange(query, all).toInstant())
                .isEqualTo(at.plusSeconds(30).toInstant());
    }

    private void addVersion(
            JdbcTemplate jdbc,
            String id,
            int version,
            String polygon,
            OffsetDateTime from,
            OffsetDateTime to) {
        jdbc.update(
                "INSERT INTO"
                    + " airspace_version(airspace_version_id,airspace_id,version_no,kind_code,boundary,valid_from,valid_to,created_at)"
                    + " VALUES"
                    + " (?,?,?,'PROHIBITED',ST_Multi(ST_GeomFromText(?,4326)),?,?,current_timestamp)",
                id + "-v" + version,
                id,
                version,
                polygon,
                from,
                to);
    }

    private Request request(String ring, String hash, int version, int packageVersion)
            throws Exception {
        return new Request(
                json.readTree(
                        "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{\"district_code\":\"370502\",\"name\":\"测试区\",\"city_code\":\"370500\"},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":["
                                + ring
                                + "]}}]}"),
                "test source",
                "https://example.test/boundary",
                "test-v1",
                version,
                packageVersion,
                hash);
    }

    private void airspaceRoot(JdbcTemplate jdbc, String id) {
        jdbc.update(
                "INSERT INTO"
                    + " airspace(airspace_id,airspace_no,name,source_mode,owner_org_id,district_id,created_at,updated_at,version)"
                    + " VALUES"
                    + " (?,?,?,'live','org-map','district-map',current_timestamp,current_timestamp,0)",
                id,
                id,
                id);
    }

    private void airspace(JdbcTemplate jdbc, String id, String polygon) {
        airspaceRoot(jdbc,id);
        jdbc.update(
                "INSERT INTO"
                    + " airspace_version(airspace_version_id,airspace_id,version_no,kind_code,boundary,valid_from,created_at)"
                    + " VALUES"
                    + " (?,?,1,'PROHIBITED',ST_Multi(ST_GeomFromText(?,4326)),current_timestamp-interval"
                    + " '1 minute',current_timestamp)",
                id + "-v",
                id,
                polygon);
    }
}
