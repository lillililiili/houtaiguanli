package com.uav.lowaltitude.integration.device;

public final class DeviceProtocolCodes {

    public static final String MOCK = "MOCK_DEVICE";
    public static final String RADAR_TCP_V3_0_0 = "RADAR_TCP_V3_0_0";
    public static final String COUNTERMEASURE_TCP_4CH_V2_0 = "COUNTERMEASURE_TCP_4CH_V2_0";
    public static final String LINGYUN_MQTT_V8_6 = "LINGYUN_MQTT_V8_6";
    public static final String EO_EDGE_MQTT_20250826 = "EO_EDGE_MQTT_20250826";
    /** Passive media catalog. Never register a command adapter for this protocol. */
    public static final String EO_VIDEO_ONLY_V1 = "EO_VIDEO_ONLY_V1";
    /** Replay-only adapter route for devices created by the map/device simulator. */
    public static final String SIMULATOR_REPLAY = "SIMULATOR_REPLAY";

    private DeviceProtocolCodes() {
    }
}
