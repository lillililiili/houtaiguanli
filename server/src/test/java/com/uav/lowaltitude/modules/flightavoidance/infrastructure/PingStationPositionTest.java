package com.uav.lowaltitude.modules.flightavoidance.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.uav.lowaltitude.modules.flightavoidance.application.AdsbReceiverService;
import com.uav.lowaltitude.platform.time.AppClock;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PingStationPositionTest {
    private static final String STATION = "abcdef0123456789";
    private static final long NOW = 1_800_000_000_000L;
    private final ObjectMapper json = new ObjectMapper();

    private ObjectNode report(long observedAt) {
        ObjectNode root = json.createObjectNode();
        root.putObject("status").put("pingStationGuid", STATION)
                .put("gpsStatus", 3).put("receiverStatus", 0)
                .put("timeStamp", Instant.ofEpochMilli(observedAt).toString())
                .put("pingStationLonDD", 11.23456787).put("pingStationLatDD", -21.3);
        return root;
    }

    private PingStationPosition parse(ObjectNode root) {
        return PingStationPosition.parse(root, STATION, NOW, Set.of(STATION));
    }

    @Test
    void requiresExplicitDatumOrExactVerifiedStationAndAlwaysRejectsConflicts() {
        ObjectNode root = report(NOW);
        assertThat(PingStationPosition.parse(root, STATION, NOW, Set.of())).isNull();
        assertThat(PingStationPosition.parse(root, STATION, NOW, Set.of("0123456789abcdef"))).isNull();
        assertThat(parse(root)).isNotNull();
        root.put("coordinate_system", "WGS84");
        var p = PingStationPosition.parse(root, STATION, NOW, Set.of());
        assertThat(p.longitude()).isEqualByComparingTo("11.2345679");
        assertThat(p.latitude()).isEqualByComparingTo("-21.3");
        ObjectNode status = (ObjectNode) root.get("status");
        status.put("coordinateSystem", "WGS-84");
        assertThat(parse(root)).isNotNull();
        for (String bad : new String[]{"", "GCJ-02", "BD09", "CGCS2000"}) {
            status.put("coordinateSystem", bad);
            assertThat(parse(root)).isNull();
        }
        status.putNull("coordinateSystem");
        assertThat(parse(root)).isNull();
        status.put("coordinateSystem", "WGS-84");
        root.put("coordinate_system", "GCJ02");
        assertThat(parse(root)).isNull();
    }

    @Test
    void verifiedStationConfigurationIsFailClosed() {
        assertThat(PingStationPosition.verifiedStations("")).isEmpty();
        assertThat(PingStationPosition.verifiedStations("*")).isEmpty();
        assertThat(PingStationPosition.verifiedStations(STATION + ",*")).isEmpty();
        assertThat(PingStationPosition.verifiedStations(STATION + ",")).isEmpty();
        assertThat(PingStationPosition.verifiedStations(" " + STATION.toUpperCase() + " ")).containsExactly(STATION);
    }

    @Test
    void requiresFreshMatchingHealthyStationAndRealFix() {
        assertThat(parse(report(NOW - 60_001))).isNull();
        assertThat(parse(report(NOW + 5_001))).isNull();
        assertThat(parse(report(NOW - 60_000))).isNotNull();
        ObjectNode root = report(NOW);
        ObjectNode status = (ObjectNode) root.get("status");
        for (int quality : new int[]{0, 1, 5, -1}) {
            status.put("gpsStatus", quality);
            assertThat(parse(root)).isNull();
        }
        for (int quality : new int[]{2, 3, 4}) {
            status.put("gpsStatus", quality);
            assertThat(parse(root)).isNotNull();
        }
        status.put("receiverStatus", 1);
        assertThat(parse(root)).isNull();
        status.put("receiverStatus", 0).put("pingStationGuid", "0123456789abcdef");
        assertThat(parse(root)).isNull();
        status.put("pingStationGuid", STATION).put("timeStamp", "invalid");
        assertThat(parse(root)).isNull();
    }

    @Test
    void missingOrInvalidCoordinatesNeverFallBackToAircraftFields() {
        ObjectNode root = report(NOW);
        ObjectNode status = (ObjectNode) root.get("status");
        status.put("pingStationLonDD", 181);
        assertThat(parse(root)).isNull();
        status.put("pingStationLonDD", 0).put("pingStationLatDD", 0);
        assertThat(parse(root)).isNull();
        status.put("pingStationLonDD", 20).put("pingStationLatDD", -91);
        assertThat(parse(root)).isNull();
        status.put("pingStationLatDD", "bad");
        assertThat(parse(root)).isNull();
        status.put("latDD", 4).put("lonDD", 11).remove("pingStationLatDD");
        assertThat(parse(root)).isNull();
    }

    @Test
    void malformedOrDelayedPositionsDoNotDropHeartbeatOrReplaceNewestInBatch() throws Exception {
        var service = mock(AdsbReceiverService.class);
        var clock = mock(AppClock.class);
        when(clock.nowMillis()).thenReturn(NOW);
        when(service.stationHeartbeat(STATION, NOW)).thenReturn(true);
        doThrow(new IllegalStateException()).when(service).receiveStationPosition(any(), anyLong());
        var listener = new PingStationUdpListener(service, json, clock, false, 0, 1_000);
        listener.configureVerifiedStations(STATION);
        for (long offset : new long[]{2_000, 0, 1_000, 70_000})
            listener.handle(report(NOW - offset).toString(), "test");
        assertThat(listener.flush()).isOne();
        var latest = ArgumentCaptor.forClass(PingStationPosition.class);
        verify(service).receiveStationPosition(latest.capture(), anyLong());
        assertThat(latest.getValue().observedAt()).isEqualTo(NOW);
        verify(service).stationHeartbeat(STATION, NOW);
    }
}
