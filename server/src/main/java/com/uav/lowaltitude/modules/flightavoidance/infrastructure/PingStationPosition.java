package com.uav.lowaltitude.modules.flightavoidance.infrastructure;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.uav.lowaltitude.integration.geo.JsonCoordinateContract;
import com.uav.lowaltitude.platform.geo.Wgs84Coordinates;

/** pingStation ICD 2.2 固定站位置，只解析状态中的设备坐标。不从航班或 GPS 定位等级推断坐标系。 */
public record PingStationPosition(String stationGuid, BigDecimal longitude, BigDecimal latitude, long observedAt) {
    public boolean fresh(long now) {
        // 站点状态周期为 30 秒，最多两个周期，未来容差与航班接收相同。
        return observedAt >= now - 60_000L && observedAt <= now + 5_000L;
    }

    static Set<String> verifiedStations(String setting) {
        if (setting == null || setting.isBlank()) return Set.of();
        Set<String> stations = new HashSet<>();
        for (String raw : setting.split(",", -1)) {
            String station = raw.trim().toLowerCase(Locale.ROOT);
            if (!station.matches("[0-9a-f]{16}")) return Set.of();
            stations.add(station);
        }
        return Set.copyOf(stations);
    }

    static PingStationPosition parse(JsonNode root, String guid, long now, Set<String> verifiedStations) {
        JsonNode status = root.path("status");
        JsonNode gps = status.path("gpsStatus"), receiver = status.path("receiverStatus");
        JsonNode lon = status.path("pingStationLonDD"), lat = status.path("pingStationLatDD");
        if (!status.path("pingStationGuid").isTextual()
                || !guid.equalsIgnoreCase(status.get("pingStationGuid").textValue())
                || !gps.isIntegralNumber() || !gps.canConvertToInt() || gps.intValue() < 2 || gps.intValue() > 4
                || !receiver.isIntegralNumber() || !receiver.canConvertToInt() || receiver.intValue() != 0
                || !lon.isNumber() || !lat.isNumber() || !status.path("timeStamp").isTextual()
                || !Wgs84Coordinates.isValidPoint(lon.doubleValue(), lat.doubleValue())) return null;
        try {
            // ICD 对站址只约定十进制度。核实过的站点可以省略声明，但不能提交冲突声明。
            if (root.has("coordinate_system") || root.has("coordinateSystem")
                    || status.has("coordinate_system") || status.has("coordinateSystem")) {
                JsonCoordinateContract.requireWgs84(root, status);
            } else if (!verifiedStations.contains(guid)) return null;
            Wgs84Coordinates.requirePoint(lon.decimalValue(), lat.decimalValue(), "WGS-84");
            BigDecimal longitude = lon.decimalValue().setScale(7, RoundingMode.HALF_UP);
            BigDecimal latitude = lat.decimalValue().setScale(7, RoundingMode.HALF_UP);
            if (longitude.signum() == 0 && latitude.signum() == 0) return null;
            long observedAt = Instant.parse(status.get("timeStamp").textValue()).toEpochMilli();
            var position = new PingStationPosition(guid, longitude, latitude, observedAt);
            return position.fresh(now) ? position : null;
        } catch (IllegalArgumentException | DateTimeParseException | ArithmeticException ignored) {
            // 不合格的位置不影响原有心跳。
            return null;
        }
    }
}
