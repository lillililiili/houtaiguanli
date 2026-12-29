package com.uav.lowaltitude.modules.device.infrastructure;

import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;
import com.uav.lowaltitude.modules.device.api.VideoLocationController.Input;
import com.uav.lowaltitude.platform.geo.Wgs84;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class VideoLocationRepository {
    private final JdbcTemplate jdbc;

    public VideoLocationRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** No writes to integration sources, media profiles, status bindings or device state. */
    public int update(String id, Input input, String org, String district, long now) {
        return jdbc.update("""
                UPDATE ops_device SET longitude=?, latitude=?, coordinate_system=?, version=version+1, updated_at=?
                WHERE device_id=? AND version=? AND deleted_at IS NULL
                  AND device_type_code='eo' AND source_id=device_id AND source_mode='live' AND simulated=FALSE
                  AND EXISTS (SELECT 1 FROM ops_integration_source src
                      WHERE src.source_id=ops_device.source_id AND src.protocol_code=?
                        AND src.source_mode='live' AND src.simulated=FALSE AND src.enabled=ops_device.enabled)
                  AND NOT EXISTS (SELECT 1 FROM ops_device other
                      WHERE other.source_id=ops_device.source_id AND other.device_id<>ops_device.device_id)
                  AND EXISTS (SELECT 1 FROM device_business_scope scope
                      JOIN app_org o ON o.org_id=scope.owner_org_id
                      JOIN app_district r ON r.district_id=scope.district_id
                      WHERE scope.ops_device_id=ops_device.device_id AND scope.owner_org_id=? AND scope.district_id=?
                        AND o.enabled=TRUE AND o.deleted_at IS NULL AND r.enabled=TRUE)
                """, input.longitude(), input.latitude(), input.clear() ? null : Wgs84.DEVICE_NAME, now,
                id, input.version(), DeviceProtocolCodes.EO_VIDEO_ONLY_V1, org, district);
    }
}
