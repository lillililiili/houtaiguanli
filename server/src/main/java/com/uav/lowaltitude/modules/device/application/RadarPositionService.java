package com.uav.lowaltitude.modules.device.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.RadarPositionRepository;
import com.uav.lowaltitude.modules.device.infrastructure.RadarPositionRepository.Sample;
import com.uav.lowaltitude.platform.audit.AuditService;
import com.uav.lowaltitude.platform.geo.Wgs84;
import com.uav.lowaltitude.platform.geo.Wgs84Coordinates;
import com.uav.lowaltitude.platform.time.AppClock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Station location only. This never verifies a target reference or updates a track. */
@Service
public class RadarPositionService {
    private static final int SAMPLE_COUNT = 20;
    private static final long WINDOW_MILLIS = 60_000;
    // Conservative first-fix guards, not an accuracy claim or an RTK fixed-solution flag.
    private static final int MIN_SATELLITES = 4;
    private static final BigDecimal MAX_AXIS_SPAN = new BigDecimal("0.0001");

    private final RadarPositionRepository positions;
    private final DeviceRepository devices;
    private final AppClock clock;
    private final AuditService audit;

    public RadarPositionService(RadarPositionRepository positions, DeviceRepository devices,
                                AppClock clock, AuditService audit) {
        this.positions = positions;
        this.devices = devices;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void onRtk(String device, String source, String key, String frame, long receivedAt) {
        long now = clock.nowMillis();
        if (receivedAt < now - WINDOW_MILLIS || receivedAt > now) return;
        var samples = positions.recent(device, source, key, now - WINDOW_MILLIS, now, SAMPLE_COUNT);
        if (samples.size() != SAMPLE_COUNT || !samples.get(0).current()) return;

        Sample latest = samples.get(0);
        BigDecimal minLon = latest.longitude(), maxLon = minLon, minLat = latest.latitude(), maxLat = minLat;
        BigDecimal sumLon = BigDecimal.ZERO, sumLat = BigDecimal.ZERO;
        for (var sample : samples) {
            var lon = sample.longitude();
            var lat = sample.latitude();
            if (sample.satellites() < MIN_SATELLITES || (lon.signum() == 0 && lat.signum() == 0)
                    || !Wgs84Coordinates.isValidPoint(lon.doubleValue(), lat.doubleValue())) return;
            minLon = minLon.min(lon);
            maxLon = maxLon.max(lon);
            minLat = minLat.min(lat);
            maxLat = maxLat.max(lat);
            sumLon = sumLon.add(lon);
            sumLat = sumLat.add(lat);
        }
        if (maxLon.subtract(minLon).compareTo(MAX_AXIS_SPAN) > 0
                || maxLat.subtract(minLat).compareTo(MAX_AXIS_SPAN) > 0) return;
        var count = BigDecimal.valueOf(samples.size());
        var longitude = sumLon.divide(count, 7, RoundingMode.HALF_UP);
        var latitude = sumLat.divide(count, 7, RoundingMode.HALF_UP);
        if (longitude.signum() == 0 && latitude.signum() == 0) return;
        Wgs84Coordinates.requirePoint(longitude, latitude, Wgs84.DEVICE_NAME);
        if (!positions.locate(device,source,key,frame,latest,longitude,latitude,now)) return;

        String detail = (latest.simulated() ? "模拟雷达" : "雷达") + " RTK 自动补齐安装位置（WGS-84，"
                + SAMPLE_COUNT + " 帧），仅用于站址定位";
        devices.addEvent(UUID.randomUUID().toString(), device, "CATALOG_UPDATED", "INFO", detail, now, latest.simulated());
        audit.record(null, "SYSTEM", null, "devices", "radar_rtk_location", "device", device,
                detail + "，原版本 " + latest.version(), "SUCCESS", null, null);
    }
}
