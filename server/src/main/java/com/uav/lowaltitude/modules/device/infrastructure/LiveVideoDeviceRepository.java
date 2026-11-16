package com.uav.lowaltitude.modules.device.infrastructure;

import java.sql.Timestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;
import com.uav.lowaltitude.modules.device.api.LiveVideoDeviceDtos.Input;

@Repository
public class LiveVideoDeviceRepository {
    private final JdbcTemplate jdbc;

    public LiveVideoDeviceRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean activeScope(String org, String district) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM app_org o CROSS JOIN app_district d
                WHERE o.org_id=? AND d.district_id=? AND o.enabled=TRUE
                AND o.deleted_at IS NULL AND d.enabled=TRUE
                """, Long.class, org, district) == 1;
    }

    public void insert(String id, Input input, long now) {
        jdbc.update("""
                INSERT INTO ops_integration_source(source_id,source_code,name,protocol_code,protocol_version,
                    source_mode,enabled,simulated,version,created_at,updated_at)
                VALUES (?,?,?,?, '1','live',TRUE,FALSE,0,?,?)
                """, id,"video-"+id,input.name(),DeviceProtocolCodes.EO_VIDEO_ONLY_V1,now,now);
        jdbc.update("""
                INSERT INTO ops_device(device_id,source_id,external_device_id,device_no,name,device_type_code,
                    device_type_name,channel,vendor,model,address,owner_name,region_name,enabled,source_mode,
                    simulated,version,created_at,updated_at)
                VALUES (?,?,?,?,?,'eo','光电设备','仅视频',?,?,?,
                    (SELECT name FROM app_org WHERE org_id=?),(SELECT name FROM app_district WHERE district_id=?),
                    TRUE,'live',FALSE,0,?,?)
                """,id,id,input.deviceNo(),input.deviceNo(),input.name(),input.vendor(),input.model(),input.address(),
                input.ownerOrgId(),input.districtId(),now,now);
        jdbc.update("""
                INSERT INTO device_business_scope(ops_device_id,owner_org_id,district_id,created_at,updated_at)
                VALUES (?,?,?,?,?)
                """,id,input.ownerOrgId(),input.districtId(),new Timestamp(now),new Timestamp(now));
    }

    public int update(String id, Input input, long now) {
        return jdbc.update("""
                UPDATE ops_device SET name=?,vendor=?,model=?,address=?,version=version+1,updated_at=?
                WHERE device_id=? AND version=? AND deleted_at IS NULL
                AND device_type_code='eo' AND source_id=device_id AND source_mode='live' AND simulated=FALSE
                AND EXISTS (SELECT 1 FROM ops_integration_source s
                    WHERE s.source_id=ops_device.source_id AND s.protocol_code=?)
                """,input.name(),input.vendor(),input.model(),input.address(),now,id,input.version(),
                DeviceProtocolCodes.EO_VIDEO_ONLY_V1);
    }
}
