package com.uav.lowaltitude.modules.device.application;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.uav.lowaltitude.integration.device.radar.RadarV300Codec;
import com.uav.lowaltitude.integration.device.radar.RadarV300PayloadDecoder.TrackBatch;
import com.uav.lowaltitude.integration.device.radar.RadarV300PayloadDecoder.PointBatch;
import com.uav.lowaltitude.integration.device.radar.RadarV300PayloadDecoder.Rtk;
import com.uav.lowaltitude.modules.device.infrastructure.ProtocolDataRepository;
import com.uav.lowaltitude.modules.fusion.FusionContracts.SourceObservationPort;

/**
 * 雷达 TCP 航迹帧：ops inbox + 航迹落库 + 阶段 2 信封在同一事务。
 * 点迹和 RTK 分别落库，不提升到航迹。站址补录与本帧接收同一事务。
 */
@Service
public class LiveRadarFrameIngestService {

    private final ProtocolDataRepository protocolData;
    private final SourceObservationPort port;
    private final RadarPositionService positions;

    public LiveRadarFrameIngestService(ProtocolDataRepository protocolData, SourceObservationPort port) {
        this(protocolData, port, null);
    }

    @Autowired
    public LiveRadarFrameIngestService(ProtocolDataRepository protocolData, SourceObservationPort port,
                                       RadarPositionService positions) {
        this.protocolData = protocolData;
        this.port = port;
        this.positions = positions;
    }

    static String trackMessageKey(String opsDeviceId, TrackBatch batch) {
        return opsDeviceId + ":" + Long.toUnsignedString(batch.radarBootMicros()) + ":"
                + Integer.toUnsignedString(RadarV300Codec.COMMAND_UPLOAD_TRACK_V3) + ":" + batch.payloadFrameId();
    }

    /**
     * @return false 表示 ops {@code live-device:} 已有同一键，整帧（含提升）跳过
     */
    @Transactional
    public boolean ingestTrack(String opsSourceId, String opsDeviceId, String deviceNo, String sourceCode,
                               TrackBatch batch, byte[] raw, long receivedAt) {
        String key = trackMessageKey(opsDeviceId, batch);
        if (!protocolData.insertInbox(opsSourceId, opsDeviceId, key, raw, receivedAt)) return false;
        protocolData.saveTrackBatch(opsDeviceId, deviceNo, batch, receivedAt);
        String envelopeDeviceId = sourceCode == null || sourceCode.isBlank() ? deviceNo : sourceCode.trim();
        port.accept(List.of(LiveRadarPromotionAssembler.frame(envelopeDeviceId, batch,
                protocolData.derivedLonLat(opsDeviceId, batch.radarBootMicros()))));
        protocolData.inboxProcessed(opsDeviceId, key, receivedAt);
        return true;
    }

    @Transactional
    public boolean ingestPoints(String sourceId,String deviceId,String key,PointBatch batch,byte[] raw,long receivedAt) {
        if (!protocolData.insertInbox(sourceId,deviceId,key,raw,receivedAt)) return false;
        protocolData.savePointSummary(deviceId,batch,receivedAt);
        protocolData.inboxProcessed(deviceId,key,receivedAt);
        return true;
    }

    @Transactional
    public boolean ingestRtk(String sourceId,String deviceId,String key,String frameId,Rtk rtk,byte[] raw,long receivedAt) {
        if (!protocolData.insertInbox(sourceId,deviceId,key,raw,receivedAt)) return false;
        protocolData.saveRtk(deviceId,key,frameId,rtk,receivedAt);
        protocolData.inboxProcessed(deviceId,key,receivedAt);
        if (positions != null) positions.onRtk(deviceId,sourceId,key,frameId,receivedAt);
        return true;
    }

    /** Keep the deployed R2 heartbeat handler independent of RTK station positioning. */
    @Transactional
    public boolean ingestHeartbeat(String sourceId,String deviceId,String key,String frameId,byte[] raw,long receivedAt) {
        if (!protocolData.insertInbox(sourceId,deviceId,key,raw,receivedAt)) return false;
        protocolData.saveRadarHeartbeat(deviceId,frameId,receivedAt);
        protocolData.inboxProcessed(deviceId,key,receivedAt);
        return true;
    }

    @Transactional
    public boolean ingestRegisters(String sourceId,String deviceId,String key,String frameId,java.util.Map<String,Object> registers,byte[] raw,long receivedAt) {
        if (!protocolData.insertInbox(sourceId,deviceId,key,raw,receivedAt)) return false;
        protocolData.saveRadarRegisters(deviceId,frameId,registers,receivedAt);
        protocolData.inboxProcessed(deviceId,key,receivedAt);
        return true;
    }
}
