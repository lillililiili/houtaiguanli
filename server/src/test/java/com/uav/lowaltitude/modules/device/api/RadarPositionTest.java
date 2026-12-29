package com.uav.lowaltitude.modules.device.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;

import com.uav.lowaltitude.integration.device.radar.RadarV300PayloadDecoder.Rtk;
import com.uav.lowaltitude.modules.device.application.LiveRadarFrameIngestService;
import com.uav.lowaltitude.platform.time.AppClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties={"app.live-device.enabled=false","app.mqtt.enabled=false","app.dev-seed.enabled=false"})
@Import(DeviceMonitoringPostgresFixture.NoScheduledJobs.class)
@ActiveProfiles("test")
@Transactional
class RadarPositionTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired LiveRadarFrameIngestService ingest;
    @Autowired AppClock clock;

    private final String id = UUID.randomUUID().toString();
    private final String source = UUID.randomUUID().toString();
    private String session = UUID.randomUUID().toString();
    private long base;
    private static final Rtk FIX = new Rtk(new BigDecimal("32.123456789"), new BigDecimal("115.567812345"),
            BigDecimal.ZERO, 18, 900);

    @BeforeEach
    void register() {
        base = clock.nowMillis() - 30_000;
        jdbc.update("""
                INSERT INTO ops_integration_source (source_id,source_code,name,protocol_code,source_mode,
                    enabled,simulated,created_at,updated_at)
                VALUES (?,?,'测试雷达来源','RADAR_TCP_V3_0_0','live',TRUE,FALSE,?,?)
                """, source,source,base,base);
        jdbc.update("""
                INSERT INTO ops_device (device_id,source_id,external_device_id,device_no,name,device_type_code,
                    device_type_name,channel,enabled,source_mode,simulated,version,created_at,updated_at)
                VALUES (?,?,?,?,'位置测试','radar','雷达','TCP',TRUE,'live',FALSE,3,?,?)
                """,id,source,id,id,base,base);
        jdbc.update("INSERT INTO radar_v3_profile(device_id,rtk_enabled,updated_at) VALUES (?,TRUE,?)",id,base);
        jdbc.update("""
                INSERT INTO device_connection_lease(device_id,owner_id,lease_token,lease_until,updated_at)
                VALUES (?,'isolated',?,?,?)
                """,id,session,base+120_000,base);
    }

    @Test
    void r2HeartbeatRemainsIdempotentAndDoesNotCountAsAPositionSample() {
        String key = id + ":heartbeat:" + session + ":1";
        assertThat(ingest.ingestHeartbeat(source, id, key, "1", new byte[]{1}, base)).isTrue();
        assertThat(ingest.ingestHeartbeat(source, id, key, "1", new byte[]{1}, base)).isFalse();
        assertThat(count("SELECT COUNT(*) FROM ops_device_state WHERE device_id=? AND connectivity='ONLINE'")).isOne();
        assertThat(count("SELECT COUNT(*) FROM radar_rtk_sample WHERE device_id=?")).isZero();
        stillMissing();
    }

    private boolean frame(int number, Rtk fix, long at) {
        String key = id + ":rtk:" + session + ":" + number;
        return ingest.ingestRtk(source,id,key,Integer.toString(number),fix,new byte[]{1},at);
    }

    private void frames(int from, int count) {
        for (int n=from; n<from+count; n++) assertThat(frame(n,FIX,base+n*500L)).isTrue();
    }

    private int count(String sql) { return jdbc.queryForObject(sql,Integer.class,id); }

    private void stillMissing() {
        assertThat(count("SELECT COUNT(*) FROM ops_device WHERE device_id=? AND longitude IS NULL AND latitude IS NULL AND version=3")).isOne();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE object_id=? AND action='radar_rtk_location'")).isZero();
    }

    @Test
    void fillsEmptyLocationOnceWithoutVerifyingTrackReferenceOrCopyingInvalidAltitude() {
        frames(1,19);
        assertThat(frame(19,FIX,base+9_600)).isFalse();
        stillMissing();
        frames(20,1);
        var row=jdbc.queryForMap("SELECT * FROM ops_device WHERE device_id=?",id);
        assertThat((BigDecimal)row.get("longitude")).isEqualByComparingTo("115.5678123");
        assertThat((BigDecimal)row.get("latitude")).isEqualByComparingTo("32.1234568");
        assertThat(row.get("coordinate_system")).isEqualTo("WGS-84");
        assertThat(row.get("altitude_m")).isNull();
        assertThat(count("SELECT COUNT(*) FROM radar_site_reference WHERE device_id=? AND verified=FALSE")).isOne();
        var drift = new Rtk(FIX.latitudeDeg(),new BigDecimal("115.567832345"),BigDecimal.ZERO,18,0);
        for (int n=21; n<=40; n++) assertThat(frame(n,drift,base+n*500L)).isTrue();
        assertThat(jdbc.queryForMap("SELECT * FROM ops_device WHERE device_id=?",id)).isEqualTo(row);
        assertThat(count("SELECT COUNT(*) FROM radar_rtk_sample WHERE device_id=?")).isEqualTo(40);
        assertThat(count("SELECT COUNT(*) FROM device_event_log WHERE device_id=? AND event_type='CATALOG_UPDATED' AND simulated=FALSE")).isOne();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE object_id=? AND action='radar_rtk_location' AND user_id IS NULL")).isOne();
    }

    @Test
    void preservesExistingInstallationEvenWhenPositionHasChanged() {
        jdbc.update("UPDATE ops_device SET longitude=112,latitude=22,coordinate_system='WGS-84' WHERE device_id=?",id);
        var before=jdbc.queryForMap("SELECT * FROM ops_device WHERE device_id=?",id);
        frames(1,20);
        assertThat(jdbc.queryForMap("SELECT * FROM ops_device WHERE device_id=?",id)).isEqualTo(before);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE object_id=? AND action='radar_rtk_location'")).isZero();
    }

    @Test
    void oldSessionsAndStaleFramesCannotCompleteANewWindow() {
        frames(1,19);
        session=UUID.randomUUID().toString();
        jdbc.update("UPDATE device_connection_lease SET lease_token=? WHERE device_id=?",session,id);
        frame(0,FIX,base-180_000);
        frames(1,19);
        stillMissing();
        frames(20,1);
        assertThat(count("SELECT COUNT(*) FROM ops_device WHERE device_id=? AND longitude IS NOT NULL AND version=4")).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings={"outlier","no_fix","zero","bad_latitude","bad_longitude","stale","future","different_source"})
    void requiresTwentyReliableFrames(String condition) {
        frames(1,19);
        var fix = switch (condition) {
            case "outlier" -> new Rtk(FIX.latitudeDeg(),BigDecimal.valueOf(115),BigDecimal.ZERO,12,0);
            case "zero" -> new Rtk(BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,18,0);
            case "no_fix" -> new Rtk(FIX.latitudeDeg(),FIX.longitudeDeg(),BigDecimal.ZERO,0,0);
            case "bad_latitude" -> new Rtk(BigDecimal.valueOf(-91),FIX.longitudeDeg(),BigDecimal.ZERO,12,0);
            case "bad_longitude" -> new Rtk(FIX.latitudeDeg(),BigDecimal.valueOf(181),BigDecimal.ZERO,12,0);
            default -> FIX;
        };
        if (condition.equals("different_source")) {
            String other=UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO ops_integration_source (source_id,source_code,name,protocol_code,source_mode,
                        enabled,simulated,created_at,updated_at)
                    VALUES (?,?,'另一来源','RADAR_TCP_V3_0_0','live',TRUE,FALSE,?,?)
                    """,other,other,base,base);
            ingest.ingestRtk(other,id,id+":rtk:"+session+":20","20",FIX,new byte[]{2},base+10_000);
        } else {
            long at=switch(condition) {
                case "stale" -> base-180_000;
                case "future" -> base+180_000;
                default -> base+10_000;
            };
            frame(20,fix,at);
        }
        stillMissing();
        assertThat(count("SELECT COUNT(*) FROM radar_rtk_sample WHERE device_id=?")).isEqualTo(20);
    }

    @ParameterizedTest
    @ValueSource(strings={"disabled","lease","source","protocol","simulated_mismatch"})
    void refusesStaleAndMismatchedBindings(String condition) {
        frames(1,19);
        switch (condition) {
            case "disabled" -> jdbc.update("UPDATE ops_device SET enabled=FALSE WHERE device_id=?",id);
            case "lease" -> jdbc.update("UPDATE device_connection_lease SET lease_until=? WHERE device_id=?",base,id);
            case "source" -> jdbc.update("UPDATE ops_integration_source SET enabled=FALSE WHERE source_id=?",source);
            case "protocol" -> jdbc.update("UPDATE ops_integration_source SET protocol_code='EO_VIDEO_ONLY_V1' WHERE source_id=?",source);
            case "simulated_mismatch" -> jdbc.update("UPDATE ops_integration_source SET simulated=TRUE WHERE source_id=?",source);
        }
        frames(20,1);
        stillMissing();
    }

    @Test
    void qaSimulationStaysMarkedAsSimulated() {
        jdbc.update("UPDATE ops_device SET simulated=TRUE WHERE device_id=?",id);
        jdbc.update("UPDATE ops_integration_source SET simulated=TRUE WHERE source_id=?",source);
        frames(1,20);
        assertThat(count("SELECT COUNT(*) FROM ops_device WHERE device_id=? AND simulated=TRUE AND longitude IS NOT NULL")).isOne();
        assertThat(count("SELECT COUNT(*) FROM device_event_log WHERE device_id=? AND event_type='CATALOG_UPDATED' AND simulated=TRUE")).isOne();
    }
}
