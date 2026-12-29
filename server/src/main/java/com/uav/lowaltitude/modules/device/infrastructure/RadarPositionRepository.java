package com.uav.lowaltitude.modules.device.infrastructure;

import java.math.BigDecimal;
import java.util.List;

import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;
import com.uav.lowaltitude.platform.config.SimulationPolicy;
import com.uav.lowaltitude.platform.geo.Wgs84;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RadarPositionRepository {
    private final JdbcTemplate jdbc;
    private final SimulationPolicy simulation;

    public RadarPositionRepository(JdbcTemplate jdbc, SimulationPolicy simulation) {
        this.jdbc = jdbc;
        this.simulation = simulation;
    }

    public record Sample(BigDecimal longitude, BigDecimal latitude, int satellites, boolean simulated,
                         long version, boolean current) { }

    // saveRtk already locked the catalog and state rows in this transaction.
    // A reconnected receiver can reuse frame numbers. Do not combine leases, historical
    // samples without a message key, or frames from a different integration source.
    public List<Sample> recent(String device, String source, String key, long since, long now, int count) {
        return jdbc.query("""
                SELECT r.longitude_deg,r.latitude_deg,r.satellite_count,d.simulated,d.version,
                       CASE WHEN r.protocol_message_key=? THEN 1 ELSE 0 END AS current_frame
                FROM ops_device d
                JOIN ops_integration_source s ON s.source_id=d.source_id
                JOIN device_connection_lease l ON l.device_id=d.device_id
                JOIN radar_rtk_sample r ON r.device_id=d.device_id
                JOIN inbox_message i ON i.source='live-device:' || d.device_id
                     AND i.source_msg_id=r.protocol_message_key AND i.ops_source_id=s.source_id
                     AND i.processing_status='PROCESSED' AND i.received_at=r.received_at
                WHERE d.device_id=? AND d.source_id=? AND d.device_type_code='radar'
                  AND d.deleted_at IS NULL AND d.enabled=TRUE AND s.enabled=TRUE
                  AND d.source_mode='live' AND s.source_mode='live' AND s.simulated=d.simulated
                  AND (? OR d.simulated=FALSE) AND s.protocol_code=?
                  AND d.longitude IS NULL AND d.latitude IS NULL
                  AND l.lease_until>? AND r.received_at BETWEEN ? AND ?
                  AND r.protocol_message_key=d.device_id || ':rtk:' || l.lease_token || ':' || r.frame_id
                ORDER BY r.received_at DESC, current_frame DESC, r.frame_id DESC
                FETCH FIRST ? ROWS ONLY
                """,(rs,n) -> new Sample(rs.getBigDecimal("longitude_deg"),rs.getBigDecimal("latitude_deg"),
                rs.getInt("satellite_count"),rs.getBoolean("simulated"),rs.getLong("version"),
                rs.getInt("current_frame")==1), key,device,source,simulation.allowed(),
                DeviceProtocolCodes.RADAR_TCP_V3_0_0,now,since,now,count);
    }

    public boolean locate(String device, String source, String key, String frame, Sample sample,
                          BigDecimal longitude, BigDecimal latitude, long now) {
        return jdbc.update("""
                UPDATE ops_device SET longitude=?,latitude=?,coordinate_system=?,updated_at=?,version=version+1
                WHERE device_id=? AND source_id=? AND version=? AND simulated=?
                  AND longitude IS NULL AND latitude IS NULL AND enabled=TRUE AND deleted_at IS NULL
                  AND source_mode='live' AND device_type_code='radar'
                  AND EXISTS (SELECT 1 FROM ops_integration_source s WHERE s.source_id=ops_device.source_id
                      AND s.enabled=TRUE AND s.source_mode='live' AND s.simulated=ops_device.simulated
                      AND s.protocol_code=?)
                  AND EXISTS (SELECT 1 FROM device_connection_lease l WHERE l.device_id=ops_device.device_id
                      AND l.lease_until>? AND ?=l.device_id || ':rtk:' || l.lease_token || ':' || ?)
                """,longitude,latitude,Wgs84.DEVICE_NAME,now,device,source,sample.version(),sample.simulated(),
                DeviceProtocolCodes.RADAR_TCP_V3_0_0,now,key,frame)==1;
    }
}
