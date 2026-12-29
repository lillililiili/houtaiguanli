-- Minimal in-memory fixture for VideoStatusFlowTest. All identities and timestamps are synthetic.
create table ops_device (
    device_id varchar primary key, enabled boolean, source_mode varchar, simulated boolean,
    device_no varchar, source_id varchar, device_type_code varchar, deleted_at bigint,
    version bigint default 0, updated_at bigint
);
create table device_business_scope (
    ops_device_id varchar, owner_org_id varchar, district_id varchar
);
create table ops_device_state (
    device_id varchar, connectivity varchar, work_state_code varchar, received_at bigint,
    observed_at bigint, last_heartbeat_at bigint, unknown_reason varchar, metrics_json varchar,
    version bigint default 0, has_alarm boolean, health_code varchar, simulated boolean,
    health_observed_at bigint, health_source_id varchar, health_source_mode varchar,
    health_simulated boolean, alarm_observed_at bigint, alarm_source_id varchar,
    alarm_source_mode varchar, alarm_simulated boolean
);
create table eo_device_binding (
    ops_device_id varchar, device_id varchar, ops_source_id varchar, source_id varchar,
    edge_id varchar, broker_id varchar, external_device_id varchar, source_mode varchar,
    last_heartbeat_at bigint, work_state int, last_heartbeat_observed_at bigint,
    last_camera_observed_at bigint, camera_status_json varchar, heartbeat_json varchar,
    camera_received_at bigint, duplicate_count int default 0, conflict_count int default 0,
    subscribed boolean default false
);
create table mqtt_session_lease (
    broker_id varchar, owner_id varchar, lease_until bigint,
    connection_state varchar default 'CONNECTED'
);
create table mqtt_receive_diagnostic (
    seq bigint generated always as identity, diagnostic_id varchar, broker_id varchar,
    ops_device_id varchar, topic varchar, payload_hash varchar, received_at bigint, outcome varchar,
    reason varchar
);
create table mqtt_delivery_receipt (
    broker_id varchar, packet_id int, topic varchar, payload_hash varchar
);
create table mqtt_device_binding (
    ops_device_id varchar, duplicate_count int, conflict_count int, device_id varchar,
    last_sense_at bigint, last_pt_time bigint
);
create table device_command (
    device_id varchar, command_type varchar, status varchar, created_at bigint
);
create table protocol_runtime_state (
    device_id varchar, protocol_code varchar, connection_state varchar, work_state int,
    camera_status_json varchar, last_heartbeat_at bigint, coordinate_reference_state varchar,
    blocking_reason varchar, updated_at bigint, version bigint
);
create table ops_device_state_history (
    state_id varchar, device_id varchar, connectivity varchar, observed_at bigint, received_at bigint,
    metric_code varchar, metric_value double precision, metric_unit varchar, simulated boolean
);
create table device_report_cursor (
    device_id varchar, source_mode varchar, started_at bigint, closed_before bigint default 0
);
create table device_event_log (
    event_id varchar, device_id varchar, event_type varchar, level_code varchar, message varchar,
    occurred_at bigint, simulated boolean
);
create table device_report_window (
    device_id varchar, source_mode varchar, window_start bigint, first_received_at bigint,
    last_received_at bigint, simulated boolean, late_arrival boolean, heartbeat_count int default 0,
    status_count int default 0
);
create table mqtt_broker (
    broker_id varchar primary key, source_mode varchar, owner_org_id varchar, district_id varchar,
    enabled boolean
);
create table eo_edge (
    edge_id varchar primary key, broker_id varchar, source_mode varchar, owner_org_id varchar,
    district_id varchar, created_at bigint, updated_at bigint
);
create table app_org (
    org_id varchar primary key, enabled boolean, deleted_at bigint
);
create table app_district (
    district_id varchar primary key, enabled boolean
);
create table ops_integration_source (
    source_id varchar primary key, protocol_code varchar, source_mode varchar, simulated boolean,
    enabled boolean, source_code varchar, name varchar, protocol_version varchar,
    allowed_cidrs varchar, credential_ref varchar
);
create table device (
    device_id varchar
);
create table device_sensing_profile (
    device_id varchar, coverage_kind varchar, radius_m int, range_m int, azimuth_deg int, fov_deg int,
    source_label varchar, version bigint, updated_at bigint
);
create table adsb_receiver (
    device_id varchar, last_data_at bigint
);
insert into mqtt_broker values('testBroker','live','org','area',true);
insert into app_org values('org',true,null);
insert into app_district values('area',true);
insert into mqtt_session_lease(broker_id,owner_id,lease_until,connection_state) values('testBroker','worker',1800000500000,'CONNECTED');
insert into ops_device(device_id,source_id,enabled,source_mode,simulated,device_type_code) values('video','video',true,'live',false,'eo');
insert into ops_integration_source(source_id,protocol_code,source_mode,simulated,enabled) values('video','EO_VIDEO_ONLY_V1','live',false,true);
insert into device_business_scope values('video','org','area');
