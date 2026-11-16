package com.uav.lowaltitude.modules.device.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.EoEdgeRepository;
import com.uav.lowaltitude.modules.device.infrastructure.VideoMediaClient;
import com.uav.lowaltitude.modules.target.application.TargetReadService;
import com.uav.lowaltitude.platform.api.ApiException;
import com.uav.lowaltitude.platform.security.AuthUser;
import com.uav.lowaltitude.platform.time.AppClock;

class LiveDeviceVideoServiceTest {
    @TempDir Path directory;
    private final ObjectMapper json=new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    private final VideoMediaClient media=mock(VideoMediaClient.class);
    private final AppClock clock=new AppClock();
    private final String raw=UUID.randomUUID().toString(), ai=UUID.randomUUID().toString();
    private final String device=UUID.randomUUID().toString(), source=UUID.randomUUID().toString();
    private final LiveDeviceVideoService.Binding binding=new LiveDeviceVideoService.Binding(device,source,"camera-physical-1","org-a","district-a",raw,ai);
    private Map<String,Object> device() {
        return new HashMap<>(Map.of("device_id",device,"source_id",source,"external_device_id","camera-physical-1",
                "owner_org_id","org-a","district_id","district-a","source_mode","live","simulated",false,
                "enabled",true,"source_enabled",true,"device_type_code","EO"));
    }
    private LiveDeviceVideoService service() throws Exception {
        Path file=directory.resolve("bindings.json");json.writeValue(file.toFile(),List.of(binding));
        return new LiveDeviceVideoService(json,media,clock,true,file.toString());
    }
    @Test void deviceVideoIsIndependentOfTrackingAndDoesNotInventHealthOrTarget() throws Exception {
        var row=device();var before=new HashMap<>(row);
        var live=service();when(media.ready("live/"+raw)).thenReturn(true);when(media.ready("live/"+ai)).thenReturn(true);
        var video=live.video(row,null);
        assertThat(video.status()).isEqualTo("RAW");assertThat(video.simulated()).isFalse();
        assertThat(video.taskId()).isNull();assertThat(video.targetId()).isNull();assertThat(video.metadata().frames()).isEmpty();
        assertThat(video.playbackUrl()).startsWith("/api/v1/devices/"+device+"/video/streams/").doesNotContain("rtsp:","192.168.");
        var aiVideo=live.video(row,"AI");assertThat(aiVideo.status()).isEqualTo("DEVICE_AI");
        assertThat(aiVideo.streamId()).isEqualTo(ai);assertThat(aiVideo.targetId()).isNull();assertThat(aiVideo.taskId()).isNull();
        assertThat(row).isEqualTo(before);
        var edges=mock(EoEdgeRepository.class);var tracking=mock(TargetVideoService.class);var streams=mock(VideoStreamRegistry.class);
        var access=mock(DeviceAccessPolicy.class);var repo=mock(DeviceRepository.class);
        // Exercise the same dispatch used by the authorized outer service without a fake EO task.
        var outer=spy(new DeviceVideoService(access,repo,edges,tracking,streams,media,clock,
                mock(TargetReadService.class),mock(VideoDetectionAssociationService.class),live));
        doReturn(row).when(outer).authorize(device);
        assertThat(outer.video(device,"AI").status()).isEqualTo("DEVICE_AI");
        verifyNoInteractions(edges,tracking,streams);
    }
    @Test void everyResourceRechecksCurrentIdentityEnabledStateAndProvenance() throws Exception {
        var live=service();when(media.ready(anyString())).thenReturn(true);
        when(media.resource("live/"+raw,"index.m3u8")).thenReturn(new byte[]{1});
        assertThat(live.resource(device(),raw,"index.m3u8",null)).containsExactly((byte)1);
        for(var change:Map.<String,Object>of("source_id","other-source","external_device_id","other-camera",
                "owner_org_id","other-org","district_id","other-district","source_mode","replay",
                "simulated",true,"enabled",false,"source_enabled",false).entrySet()) {
            var row=device();row.put(change.getKey(),change.getValue());clearInvocations(media);
            assertThat(live.video(row,null).status()).as(change.getKey()).isEqualTo("UNAVAILABLE");
            assertThatThrownBy(()->live.resource(row,raw,"index.m3u8",null)).isInstanceOf(ApiException.class)
                    .hasMessageContaining("当前设备没有");verifyNoInteractions(media);
        }
        assertThatThrownBy(()->live.resource(device(),UUID.randomUUID().toString(),"index.m3u8",null))
                .hasMessageContaining("当前设备没有");
    }
    @Test void currentDeviceScopeIsRequiredAgainForEachManifestAndSegment() throws Exception {
        var access=mock(DeviceAccessPolicy.class);var repo=mock(DeviceRepository.class);
        var live=service();var user=new AuthUser("viewer","viewer","Viewer","unit",1,false,"OWN_ORG");
        when(access.requireDevicesRead()).thenReturn(user);
        when(repo.canDeleteInScope(device,"viewer","OWN_ORG")).thenReturn(true);
        when(repo.find(device)).thenReturn(device());
        when(media.ready(anyString())).thenReturn(true);
        when(media.resource("live/"+raw,"index.m3u8")).thenReturn(new byte[]{1});
        var outer=new DeviceVideoService(access,repo,mock(EoEdgeRepository.class),mock(TargetVideoService.class),
                mock(VideoStreamRegistry.class),media,clock,mock(TargetReadService.class),
                mock(VideoDetectionAssociationService.class),live);
        assertThat(outer.video(device,"RAW").status()).isEqualTo("RAW");
        assertThat(outer.resource(device,raw,"index.m3u8",null)).containsExactly((byte)1);
        when(repo.canDeleteInScope(device,"viewer","OWN_ORG")).thenReturn(false);
        clearInvocations(media);
        assertThatThrownBy(()->outer.video(device,"AI")).isInstanceOfSatisfying(ApiException.class,
                e->assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(()->outer.resource(device,raw,"seg1.mp4",null)).isInstanceOfSatisfying(ApiException.class,
                e->assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(access,times(4)).requireDevicesRead();verifyNoInteractions(media);
    }
    @Test void disconnectIsVisibleAndDoesNotSilentlySwitchChannels() throws Exception {
        var live=service();when(media.ready("live/"+raw)).thenReturn(true);when(media.ready("live/"+ai)).thenReturn(false);
        assertThat(live.video(device(),"AI").status()).isEqualTo("UNAVAILABLE");
        assertThat(live.video(device(),"RAW").status()).isEqualTo("RAW");
        when(media.ready("live/"+raw)).thenReturn(false);
        var stopped=live.video(device(),"RAW");assertThat(stopped.status()).isEqualTo("UNAVAILABLE");
        assertThat(stopped.rawStream().videoStatus()).isEqualTo("INTERRUPTED");assertThat(stopped.playbackUrl()).isNull();
        assertThatThrownBy(()->live.resource(device(),raw,"index.m3u8",null))
                .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verify(media,never()).resource(anyString(),anyString());
    }
    @Test void unavailableUnselectedFeedCannotDelayTheRequestedFeed() throws Exception {
        var live=service();when(media.ready("live/"+raw)).thenReturn(true);
        assertThat(live.video(device(),"RAW").status()).isEqualTo("RAW");
        verify(media,never()).ready("live/"+ai);
        clearInvocations(media);when(media.ready("live/"+ai)).thenReturn(true);
        assertThat(live.video(device(),"AI").status()).isEqualTo("DEVICE_AI");
        verify(media,never()).ready("live/"+raw);
    }
    @Test void disabledMissingOrAmbiguousConfigurationFailsClosed() throws Exception {
        assertThat(new LiveDeviceVideoService(json,media,clock,false,"missing").video(device(),null).status()).isEqualTo("UNAVAILABLE");
        assertThatThrownBy(()->new LiveDeviceVideoService(json,media,clock,true,"missing")).hasMessageContaining("绑定配置无效");
        var file=directory.resolve("bad.json");json.writeValue(file.toFile(),List.of(binding,binding));
        assertThatThrownBy(()->new LiveDeviceVideoService(json,media,clock,true,file.toString())).hasMessageContaining("绑定配置无效");
        var other=new LiveDeviceVideoService.Binding("another-device",source,"another-camera","org-a","district-a",raw,null);
        json.writeValue(file.toFile(),List.of(binding,other));
        assertThatThrownBy(()->new LiveDeviceVideoService(json,media,clock,true,file.toString())).hasMessageContaining("绑定配置无效");
        Files.writeString(file,"[{\"url\":\"rtsp://private-secret\"}]");
        assertThatThrownBy(()->new LiveDeviceVideoService(json,media,clock,true,file.toString()))
                .hasMessageNotContaining("private-secret").hasNoCause();
    }
    @Test void unsupportedChoiceAndResourceTraversalAreRejectedBeforeMediaAccess() throws Exception {
        var live=service();
        assertThatThrownBy(()->live.video(device(),"ANY")).hasMessageContaining("RAW 或 AI");
        assertThatThrownBy(()->live.resource(device(),raw,"../index.m3u8",null)).hasMessageContaining("路径无效");
        assertThatThrownBy(()->live.resource(device(),raw,"index.m3u8","bad-session")).hasMessageContaining("会话无效");
        verifyNoInteractions(media);
    }
}
