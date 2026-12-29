package com.uav.lowaltitude.modules.device.application;

import com.uav.lowaltitude.integration.device.DeviceProtocolCodes;

/**
 * Capability of the registered station protocol, independent of current connectivity,
 * a disabled RTK switch, missing coordinates or the last successful fix.
 */
public enum DevicePositionMode {
    AUTO, MANUAL, UNKNOWN;

    public static DevicePositionMode resolve(String protocol, String type, String mode, boolean simulated) {
        if (protocol == null) {
            // Only the isolated test catalog has no physical protocol or device publisher.
            return simulated && "mock".equals(mode) ? MANUAL : UNKNOWN;
        }
        return switch (protocol) {
            case DeviceProtocolCodes.RADAR_TCP_V3_0_0, DeviceProtocolCodes.LINGYUN_MQTT_V8_6,
                    "ADSB_PENDING", "ADSB_SIMULATOR" -> AUTO;
            case DeviceProtocolCodes.EO_VIDEO_ONLY_V1, DeviceProtocolCodes.EO_EDGE_MQTT_20250826 ->
                    "eo".equalsIgnoreCase(type) ? MANUAL : UNKNOWN;
            case DeviceProtocolCodes.COUNTERMEASURE_TCP_4CH_V2_0 ->
                    "countermeasure".equals(type) ? MANUAL : UNKNOWN;
            default -> UNKNOWN;
        };
    }

    public String readOnlyReason() {
        return this == AUTO ? "设备支持自动定位，安装坐标由设备上报，不能人工填写"
                : "无法确认设备定位能力，暂不能人工填写安装坐标";
    }
}
