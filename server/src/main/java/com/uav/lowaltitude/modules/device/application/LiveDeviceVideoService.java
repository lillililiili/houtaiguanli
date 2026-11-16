package com.uav.lowaltitude.modules.device.application;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import com.uav.lowaltitude.modules.device.infrastructure.VideoMediaClient;
import com.uav.lowaltitude.platform.api.ApiException;
import com.uav.lowaltitude.platform.time.AppClock;

/** Deployment-bound camera feeds. No tracking, device command or business-state writer is reachable here. */
@Service
public class LiveDeviceVideoService {
    public record Binding(String deviceId,String sourceId,String externalDeviceId,String ownerOrgId,
                          String districtId,String rawStreamId,String aiStreamId) { }
    private final Map<String,Binding> bindings;
    private final Set<String> observedReady = ConcurrentHashMap.newKeySet();
    private final VideoMediaClient media;
    private final AppClock clock;

    public LiveDeviceVideoService(ObjectMapper mapper, VideoMediaClient media, AppClock clock,
            @Value("${app.video.live.enabled:false}") boolean enabled,
            @Value("${app.video.live.bindings-file:}") String file) {
        this.media=media;this.clock=clock;
        Map<String,Binding> loaded=new HashMap<>();
        if(enabled) {
            try {
                if(file==null || file.isBlank() || Files.size(Path.of(file))>131072)
                    throw new IllegalArgumentException();
                Binding[] rows=mapper.readerFor(Binding[].class)
                        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(Path.of(file).toFile());
                if(rows==null || rows.length==0 || rows.length>128)throw new IllegalArgumentException();
                Set<String> streamIds=new HashSet<>();
                for(Binding row:rows) {
                    if(row==null || !identity(row.deviceId()) || !identity(row.sourceId())
                            || !identity(row.externalDeviceId()) || !identity(row.ownerOrgId()) || !identity(row.districtId())
                            || !streamId(row.rawStreamId()) || row.aiStreamId()!=null && !streamId(row.aiStreamId())
                            || loaded.putIfAbsent(row.deviceId(),row)!=null || !streamIds.add(row.rawStreamId())
                            || row.aiStreamId()!=null && !streamIds.add(row.aiStreamId()))throw new IllegalArgumentException();
                }
            } catch(Exception error) {
                // Never echo the configuration payload, path or a nested parser message into startup logs.
                throw new IllegalStateException("真实视频绑定配置无效；请核对设备、来源、单位及唯一视频流标识");
            }
        }
        bindings=Map.copyOf(loaded);
    }

    public DeviceVideoService.Video video(Map<String,Object> device,String requestedKind) {
        String kind=requestedKind==null?"RAW":requestedKind;
        if(!Set.of("RAW","AI").contains(kind))
            throw new ApiException(HttpStatus.BAD_REQUEST,"VIDEO_KIND_INVALID","视频通道必须为 RAW 或 AI");
        String deviceId=text(device,"device_id");
        Binding binding=binding(device);
        // A stalled unselected feed must not consume the selected feed's HTTP timeout budget.
        var raw=view(binding==null?null:binding.rawStreamId(),"RAW",deviceId,"RAW".equals(kind));
        var ai=view(binding==null?null:binding.aiStreamId(),"DEVICE_AI",deviceId,"AI".equals(kind));
        var selected="AI".equals(kind)?ai:raw;
        boolean available="AVAILABLE".equals(selected.videoStatus());
        String reason=binding==null?"真实视频未配置，或设备启用状态、来源及归属与视频绑定不一致。"
                :!available?"当前视频通道未就绪或已中断，请检查现场视频源。"
                :"AI".equals(kind)?"设备 AI 视频；未建立平台目标关联。":"设备原始视频。";
        return new DeviceVideoService.Video(deviceId,clock.nowMillis(),available?selected.streamKind():"UNAVAILABLE",
                available?"HLS":"NONE",available?selected.streamKind():null,available?selected.streamId():null,
                available?selected.playbackUrl():null,null,null,"live",false,reason,raw,ai,
                new DeviceVideoService.Metadata("NONE",deviceId,null,null,List.of()));
    }

    /** Caller re-authorizes the device for every manifest and media segment. */
    public byte[] resource(Map<String,Object> device,String id,String resource,String session) {
        VideoMediaClient.validateResource(resource);VideoMediaClient.validateSession(session);
        Binding binding=binding(device);
        if(binding==null || id==null || !id.equals(binding.rawStreamId()) && !id.equals(binding.aiStreamId()))
            throw new ApiException(HttpStatus.NOT_FOUND,"VIDEO_STREAM_NOT_CURRENT","当前设备没有该视频流");
        if(!media.ready(path(id)))
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"VIDEO_STREAM_UNAVAILABLE","视频流暂不可用，请检查现场视频源");
        return session==null?media.resource(path(id),resource):media.resource(path(id),resource,session);
    }

    private Binding binding(Map<String,Object> device) {
        String deviceId=text(device,"device_id");
        Binding binding=deviceId==null?null:bindings.get(deviceId);
        if(binding==null || !"live".equals(text(device,"source_mode")) || !Boolean.FALSE.equals(device.get("simulated"))
                || !Boolean.TRUE.equals(device.get("enabled")) || !Boolean.TRUE.equals(device.get("source_enabled"))
                || !Objects.equals(binding.sourceId(),text(device,"source_id"))
                || !Objects.equals(binding.externalDeviceId(),text(device,"external_device_id"))
                || !Objects.equals(binding.ownerOrgId(),text(device,"owner_org_id"))
                || !Objects.equals(binding.districtId(),text(device,"district_id")))return null;
        return binding;
    }
    private DeviceVideoService.StreamView view(String id,String kind,String deviceId,boolean selected) {
        if(id==null)return new DeviceVideoService.StreamView(null,kind,"NOT_CONFIGURED",null);
        if(!selected)return new DeviceVideoService.StreamView(id,kind,"NOT_CHECKED",null);
        boolean ready=media.ready(path(id));if(ready)observedReady.add(id);
        return new DeviceVideoService.StreamView(id,kind,ready?"AVAILABLE":observedReady.contains(id)?"INTERRUPTED":"WAITING",
                ready?"/api/v1/devices/"+deviceId+"/video/streams/"+id+"/index.m3u8":null);
    }
    private static String path(String id){return "live/"+id;}
    private static boolean streamId(String id){return id!=null && id.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}");}
    private static boolean identity(String id){return id!=null && !id.isBlank() && id.equals(id.trim()) && id.length()<=128;}
    private static String text(Map<String,Object> row,String key){return Objects.toString(row.get(key),null);}
}
