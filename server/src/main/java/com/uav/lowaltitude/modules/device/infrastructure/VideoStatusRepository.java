package com.uav.lowaltitude.modules.device.infrastructure;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.uav.lowaltitude.integration.mqtt.EoEdgeEnvelope;

/** Receive-only side channel for real, dedicated video rows. Never creates a controllable binding. */
@Repository
public class VideoStatusRepository {
    private static final String PREFIX = "iot-reporting/cmlc/edge/";
    private final JdbcTemplate jdbc;
    private final DeviceMonitoringEventRepository monitoring;

    public VideoStatusRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.monitoring = new DeviceMonitoringEventRepository(jdbc);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean change(String deviceId, long version, boolean bound, String brokerId, String edgeId,
                          String externalDeviceId, String orgId, String districtId, long now) {
        var devices = jdbc.queryForList("""
                SELECT d.enabled FROM ops_device d
                JOIN device_business_scope s ON s.ops_device_id=d.device_id
                JOIN ops_integration_source src ON src.source_id=d.source_id
                WHERE d.device_id=? AND d.version=? AND d.deleted_at IS NULL AND d.source_id=d.device_id
                AND d.device_type_code='eo' AND d.source_mode='live' AND d.simulated=FALSE
                AND s.owner_org_id=? AND s.district_id=? AND src.protocol_code='EO_VIDEO_ONLY_V1'
                AND src.source_mode='live' AND src.simulated=FALSE AND src.enabled=d.enabled
                AND NOT EXISTS (SELECT 1 FROM ops_device other WHERE other.source_id=d.source_id AND other.device_id<>d.device_id)
                FOR UPDATE
                """, Boolean.class, deviceId, version, orgId, districtId);
        if (devices.isEmpty()) return false;
        if (bound) {
            if (!devices.get(0) || jdbc.queryForList("""
                    SELECT b.broker_id FROM mqtt_broker b JOIN app_org o ON o.org_id=b.owner_org_id
                    JOIN app_district r ON r.district_id=b.district_id
                    WHERE b.broker_id=? AND b.source_mode='live' AND b.enabled=TRUE AND b.owner_org_id=?
                    AND b.district_id=? AND o.enabled=TRUE AND o.deleted_at IS NULL AND r.enabled=TRUE FOR UPDATE
                    """, brokerId, orgId, districtId).isEmpty()) return false;
            var existing = jdbc.queryForList("SELECT * FROM eo_edge WHERE edge_id=? FOR UPDATE", edgeId);
            if (!existing.isEmpty()) {
                var e = existing.get(0);
                if (!brokerId.equals(e.get("broker_id")) || !"live".equals(e.get("source_mode"))
                        || !orgId.equals(e.get("owner_org_id")) || !districtId.equals(e.get("district_id"))) return false;
            }
            // Both registration paths serialize on the same edge before checking the external identity.
            for (String table : List.of("eo_device_binding", "eo_video_status_binding")) {
                if (!jdbc.queryForList("SELECT ops_device_id FROM " + table
                        + " WHERE ops_device_id=? OR (edge_id=? AND external_device_id=?)",
                        deviceId, edgeId, externalDeviceId).isEmpty()) return false;
            }
            if (existing.isEmpty()) jdbc.update("""
                    INSERT INTO eo_edge(edge_id,broker_id,source_mode,owner_org_id,district_id,
                        created_at,updated_at,video_status_created) VALUES (?,?,'live',?,?,?,?,TRUE)
                    """, edgeId, brokerId, orgId, districtId, now, now);
            jdbc.update("""
                    INSERT INTO eo_video_status_binding(ops_device_id,edge_id,external_device_id,bound_at)
                    VALUES (?,?,?,?)
                    """, deviceId, edgeId, externalDeviceId, now);
        } else if (jdbc.update("DELETE FROM eo_video_status_binding WHERE ops_device_id=?", deviceId) != 1) {
            return false;
        }
        clearState(deviceId);
        jdbc.update("UPDATE ops_device SET version=version+1,updated_at=? WHERE device_id=?", now, deviceId);
        return true;
    }

    private void clearState(String deviceId) {
        jdbc.update("""
                UPDATE ops_device_state SET connectivity='UNKNOWN',last_heartbeat_at=NULL,observed_at=NULL,
                    unknown_reason=NULL,version=version+1 WHERE device_id=?
                """, deviceId);
    }

    public void suspend(String deviceId, long now) {
        if (jdbc.update("""
                UPDATE eo_video_status_binding SET subscribed=FALSE,bound_at=?,last_heartbeat_observed_at=NULL,
                    last_camera_observed_at=NULL,camera_received_at=NULL,camera_status_json=NULL WHERE ops_device_id=?
                """, now, deviceId) == 1) clearState(deviceId);
    }

    public List<String> topics(String broker) {
        return jdbc.queryForList("SELECT DISTINCT edge_id FROM eo_active_video_status WHERE broker_id=?",
                String.class, broker).stream().map(PREFIX::concat).toList();
    }

    public List<String> inactiveTopics(String broker) {
        return jdbc.queryForList("""
                SELECT e.edge_id FROM eo_edge e WHERE e.broker_id=?
                AND (e.video_status_created=TRUE OR EXISTS (SELECT 1 FROM eo_video_status_binding v WHERE v.edge_id=e.edge_id))
                AND NOT EXISTS (SELECT 1 FROM eo_active_video_status a WHERE a.edge_id=e.edge_id)
                """, String.class, broker).stream().map(PREFIX::concat).toList();
    }

    public void disconnected(String broker) {
        jdbc.update("""
                UPDATE eo_video_status_binding SET subscribed=FALSE WHERE subscribed=TRUE AND
                edge_id IN (SELECT edge_id FROM eo_edge WHERE broker_id=?)
                """, broker);
    }

    /** Only after confirmed QoS 1. A new device may share an already subscribed topic. */
    public void syncGranted(String broker, Set<String> granted) {
        var rows = jdbc.queryForList("""
                SELECT v.ops_device_id,v.edge_id,v.subscribed,a.ops_device_id AS eligible
                FROM eo_video_status_binding v JOIN eo_edge e ON e.edge_id=v.edge_id
                LEFT JOIN eo_active_video_status a ON a.ops_device_id=v.ops_device_id WHERE e.broker_id=?
                """, broker);
        for (var row : rows) {
            boolean allowed = row.get("eligible") != null && granted.contains(PREFIX + row.get("edge_id"));
            if (allowed != Boolean.TRUE.equals(row.get("subscribed")))
                jdbc.update("UPDATE eo_video_status_binding SET subscribed=? WHERE ops_device_id=? AND edge_id=?",
                        allowed, row.get("ops_device_id"), row.get("edge_id"));
        }
    }

    /** Only release headers created by this path after unsubscribe, never a shared or pre-existing edge. */
    public void released(String broker, Set<String> removed) {
        for (String topic : removed) if (topic.startsWith(PREFIX)) {
            jdbc.update("""
                    DELETE FROM eo_edge WHERE broker_id=? AND edge_id=? AND video_status_created=TRUE
                    AND NOT EXISTS (SELECT 1 FROM eo_device_binding c WHERE c.edge_id=eo_edge.edge_id)
                    AND NOT EXISTS (SELECT 1 FROM eo_video_status_binding v WHERE v.edge_id=eo_edge.edge_id)
                    """, broker, topic.substring(PREFIX.length()));
        }
    }

    public record Binding(String deviceId, String brokerId, long boundAt, boolean subscribed) { }

    public Binding lock(String edge, String external) {
        var ids = jdbc.queryForList("""
                SELECT ops_device_id FROM eo_video_status_binding WHERE edge_id=? AND external_device_id=?
                """, String.class, edge, external);
        if (ids.isEmpty()) return null;
        String id = ids.get(0);
        jdbc.queryForList("SELECT device_id FROM ops_device WHERE device_id=? FOR UPDATE", id);
        jdbc.queryForList("SELECT ops_device_id FROM eo_video_status_binding WHERE ops_device_id=? FOR UPDATE", id);
        return jdbc.query("""
                SELECT broker_id,bound_at,subscribed FROM eo_active_video_status
                WHERE ops_device_id=? AND edge_id=? AND external_device_id=?
                """, (r,n) -> new Binding(id, r.getString(1), r.getLong(2), r.getBoolean(3)),
                id, edge, external).stream().findFirst().orElse(null);
    }

    public boolean record(String id, EoEdgeEnvelope m, String camera, long receivedAt) {
        boolean heartbeat = "HeartBeat".equals(m.event());
        if (heartbeat && jdbc.update("""
                UPDATE eo_video_status_binding SET last_heartbeat_observed_at=? WHERE ops_device_id=?
                AND (last_heartbeat_observed_at IS NULL OR last_heartbeat_observed_at<?)
                """, m.timestamp(), id, m.timestamp()) == 0) return false;
        // A heartbeat with no lens values must neither replace nor refresh the previous lens observation.
        if (!heartbeat && camera == null) return false;
        if (camera != null) {
            int changed = jdbc.update("""
                    UPDATE eo_video_status_binding SET last_camera_observed_at=?,camera_received_at=?,camera_status_json=?
                    WHERE ops_device_id=? AND (last_camera_observed_at IS NULL OR last_camera_observed_at<?)
                    AND (last_heartbeat_observed_at IS NULL OR last_heartbeat_observed_at<=?)
                    """, m.timestamp(), receivedAt, camera, id, m.timestamp(), m.timestamp());
            if (!heartbeat && changed == 0) return false;
        }
        var before = monitoring.lockOrInitialize(id, receivedAt);
        if (heartbeat) {
            jdbc.update("""
                    UPDATE ops_device_state SET connectivity='ONLINE',last_heartbeat_at=?,observed_at=?,
                        received_at=?,unknown_reason=NULL,version=version+1 WHERE device_id=?
                    """, receivedAt, m.timestamp(), receivedAt, id);
            DeviceTrendRepository.record(jdbc, id, "connection_state", 1, receivedAt, false);
        }
        monitoring.accepted(before, heartbeat ? "HEARTBEAT" : "STATUS", receivedAt);
        return true;
    }

    public Map<String,Object> camera(String id, long now) {
        return jdbc.queryForList("""
                SELECT a.camera_status_json,s.last_heartbeat_at FROM eo_active_video_status a
                JOIN mqtt_session_lease l ON l.broker_id=a.broker_id
                JOIN ops_device_state s ON s.device_id=a.ops_device_id
                WHERE a.ops_device_id=? AND a.subscribed=TRUE AND s.connectivity='ONLINE'
                AND l.connection_state='CONNECTED' AND l.lease_until>?
                """, id, now).stream().findFirst().orElse(null);
    }
}
