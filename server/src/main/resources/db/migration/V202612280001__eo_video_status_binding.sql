-- A passive identity is never an eo_device_binding or a command target.
ALTER TABLE eo_edge ADD COLUMN video_status_created BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE eo_video_status_binding (
    ops_device_id VARCHAR(36) PRIMARY KEY REFERENCES ops_device(device_id),
    edge_id VARCHAR(64) NOT NULL REFERENCES eo_edge(edge_id),
    external_device_id VARCHAR(32) NOT NULL,
    bound_at BIGINT NOT NULL,
    subscribed BOOLEAN NOT NULL DEFAULT FALSE,
    last_heartbeat_observed_at BIGINT,
    last_camera_observed_at BIGINT,
    camera_received_at BIGINT,
    camera_status_json TEXT,
    UNIQUE(edge_id, external_device_id)
);

-- Recheck the immutable edge scope against the current catalog on every use.
CREATE VIEW eo_active_video_status AS
SELECT v.*, e.broker_id, e.owner_org_id, e.district_id
FROM eo_video_status_binding v
JOIN eo_edge e ON e.edge_id=v.edge_id AND e.source_mode='live'
JOIN mqtt_broker b ON b.broker_id=e.broker_id AND b.source_mode='live' AND b.enabled=TRUE
    AND b.owner_org_id=e.owner_org_id AND b.district_id=e.district_id
JOIN ops_device d ON d.device_id=v.ops_device_id AND d.enabled=TRUE AND d.deleted_at IS NULL
    AND d.source_id=d.device_id AND d.device_type_code='eo' AND d.source_mode='live' AND d.simulated=FALSE
JOIN ops_integration_source src ON src.source_id=d.source_id AND src.protocol_code='EO_VIDEO_ONLY_V1'
    AND src.enabled=TRUE AND src.source_mode='live' AND src.simulated=FALSE
JOIN device_business_scope s ON s.ops_device_id=d.device_id
    AND s.owner_org_id=e.owner_org_id AND s.district_id=e.district_id
JOIN app_org o ON o.org_id=s.owner_org_id AND o.enabled=TRUE AND o.deleted_at IS NULL
JOIN app_district r ON r.district_id=s.district_id AND r.enabled=TRUE
WHERE NOT EXISTS (SELECT 1 FROM ops_device other WHERE other.source_id=d.source_id AND other.device_id<>d.device_id)
  AND NOT EXISTS (SELECT 1 FROM eo_device_binding c WHERE c.ops_device_id=d.device_id
      OR (c.edge_id=v.edge_id AND c.external_device_id=v.external_device_id));
