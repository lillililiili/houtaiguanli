package com.uav.lowaltitude.modules.device.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.uav.lowaltitude.integration.DeviceAdapterRegistry;
import com.uav.lowaltitude.integration.SourceMode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("test") @Transactional
class LiveVideoDeviceApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired DeviceAdapterRegistry adapters;

    @Test void catalogRegistersRealVideoWithoutCreatingHealthTrackingOrControl() throws Exception {
        String token=login(); ObjectNode input=input(token); String id=create(token,input);
        mvc.perform(get("/api/v1/devices/"+id).header("Authorization",token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.protocol_code").value("EO_VIDEO_ONLY_V1"))
                .andExpect(jsonPath("$.data.device.device_type_code").value("eo"))
                .andExpect(jsonPath("$.data.device.enabled").value(true))
                .andExpect(jsonPath("$.data.device.source_mode").value("live"))
                .andExpect(jsonPath("$.data.device.simulated").value(false))
                .andExpect(jsonPath("$.data.device.connectivity").value("UNKNOWN"))
                .andExpect(jsonPath("$.data.device.last_heartbeat_at").doesNotExist())
                .andExpect(jsonPath("$.data.device.owner_org_id").value(input.path("owner_org_id").asText()));
        for (String table : new String[]{"ops_device_state","device_connection_profile","protocol_runtime_state"})
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE device_id=?",Long.class,id)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM eo_device_binding WHERE ops_device_id=?",Long.class,id)).isZero();
        assertThat(adapters.supports(SourceMode.live,"EO_VIDEO_ONLY_V1")).isFalse();
        assertThat(jdbc.queryForObject("SELECT enabled FROM ops_integration_source WHERE source_id=?",Boolean.class,id)).isTrue();
    }

    @Test void duplicateSubmissionRequiresKeyAndCannotMakeSecondDevice() throws Exception {
        String token=login(); ObjectNode input=input(token); String key=UUID.randomUUID().toString();
        mvc.perform(post("/api/v1/live-video-devices").header("Authorization",token)
                .contentType(MediaType.APPLICATION_JSON).content(input.toString())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        postDevice(token,input,key).andExpect(status().isOk());
        postDevice(token,input,key).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_REPLAY"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ops_device WHERE device_no=?",Long.class,input.path("device_no").asText())).isEqualTo(1);
    }

    @Test void updateUsesVersionAndCannotChangeScopeOrIdentity() throws Exception {
        String token=login(); ObjectNode input=input(token); String id=create(token,input);
        input.put("version",0).put("name","更新光电名称");
        update(token,id,input).andExpect(status().isOk()).andExpect(jsonPath("$.data.device.version").value(1));
        update(token,id,input).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
        input.put("version",1).put("device_no","different");
        update(token,id,input).andExpect(status().isBadRequest());
    }

    @Test void locationHasItsOwnWriteAndDoesNotReconfigureMediaOrStatus() throws Exception {
        String token=login(); ObjectNode fields=input(token); String id=create(token,fields);
        String org=fields.path("owner_org_id").asText(), district=fields.path("district_id").asText();
        // Isolated, disabled fixture. The location write must leave even a dormant status binding intact.
        jdbc.update("""
                INSERT INTO mqtt_broker(broker_id,name,host,port,client_id,allowed_cidrs,source_mode,
                    owner_org_id,district_id,enabled,created_at,updated_at)
                VALUES (?, 'disabled', 'fixture.invalid', 1, ?, '', 'live', ?, ?, FALSE, 1, 1)
                """, id,id,org,district);
        jdbc.update("""
                INSERT INTO eo_edge(edge_id,broker_id,source_mode,owner_org_id,district_id,created_at,updated_at)
                VALUES (?,?,'live',?,?,1,1)
                """,id,id,org,district);
        jdbc.update("INSERT INTO eo_video_status_binding(ops_device_id,edge_id,external_device_id,bound_at) VALUES (?,?,'camera',1)",id,id);
        var binding=jdbc.queryForMap("SELECT * FROM eo_video_status_binding WHERE ops_device_id=?",id);
        var source=jdbc.queryForMap("SELECT * FROM ops_integration_source WHERE source_id=?",id);
        var scope=jdbc.queryForMap("SELECT * FROM device_business_scope WHERE ops_device_id=?",id);
        String unchanged="SELECT device_no,name,source_id,external_device_id,enabled,channel,model,vendor,address FROM ops_device WHERE device_id=?";
        var before=jdbc.queryForMap(unchanged,id);
        String key=UUID.randomUUID().toString();
        location(token,id,point(),key).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.device.version").value(1))
                .andExpect(jsonPath("$.data.longitude").value(12.1234567))
                .andExpect(jsonPath("$.data.latitude").value(-3.7654321))
                .andExpect(jsonPath("$.data.coordinate_system").value("WGS-84"));
        mvc.perform(get("/api/v1/devices/"+id).header("Authorization",token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.device.longitude").value(12.1234567))
                .andExpect(jsonPath("$.data.device.latitude").value(-3.7654321))
                .andExpect(jsonPath("$.data.device.coordinate_system").value("WGS-84"));
        location(token,id,point(),key).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_REPLAY"));
        location(token,id,point(),UUID.randomUUID().toString()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
        // The legacy form never sends coordinates; it must not wipe a separately saved position.
        update(token,id,fields.put("version",1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.longitude").value(12.1234567));
        ObjectNode clear=mapper.createObjectNode().put("version",2).put("clear",true).putNull("longitude").putNull("latitude");
        location(token,id,clear,UUID.randomUUID().toString()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.device.version").value(3))
                .andExpect(jsonPath("$.data.longitude").doesNotExist())
                .andExpect(jsonPath("$.data.latitude").doesNotExist())
                .andExpect(jsonPath("$.data.coordinate_system").doesNotExist());
        assertThat(jdbc.queryForMap(unchanged,id)).isEqualTo(before);
        assertThat(jdbc.queryForMap("SELECT * FROM eo_video_status_binding WHERE ops_device_id=?",id)).isEqualTo(binding);
        assertThat(jdbc.queryForMap("SELECT * FROM ops_integration_source WHERE source_id=?",id)).isEqualTo(source);
        assertThat(jdbc.queryForMap("SELECT * FROM device_business_scope WHERE ops_device_id=?",id)).isEqualTo(scope);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE object_id=? AND action='live_video_device_location'",Long.class,id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM device_event_log WHERE device_id=? AND event_type='CATALOG_UPDATED'",Long.class,id)).isEqualTo(3);
        for (String table : new String[]{"ops_device_state","device_connection_profile","protocol_runtime_state"})
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE device_id=?",Long.class,id)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM eo_device_binding WHERE ops_device_id=?",Long.class,id)).isZero();
    }

    @Test void locationRejectsImplicitClearsInvalidPointsAndUnrelatedFields() throws Exception {
        String token=login(); String id=create(token,input(token));
        location(token,id,point(),UUID.randomUUID().toString()).andExpect(status().isOk());
        ObjectNode missing=point(); missing.remove("coordinate_system");
        ObjectNode noVersion=point(); noVersion.remove("version");
        for (ObjectNode invalid : new ObjectNode[]{missing, point().put("coordinate_system","GCJ-02"),
                point().put("coordinateSystem","CGCS2000"), point().put("longitude",181), point().put("latitude",-91),
                point().put("longitude",1.12345678), point().putNull("latitude"), point().put("longitude","0"),
                point().putNull("latitude").putNull("longitude"), point().put("clear",true), point().put("clear","true"),
                point().put("source_id","unrelated"), point().put("owner_org_id","other"), point().put("enabled",false)}) {
            location(token,id,invalid.put("version",1),UUID.randomUUID().toString()).andExpect(status().isBadRequest());
        }
        location(token,id,noVersion,UUID.randomUUID().toString()).andExpect(status().isBadRequest());
        location(token,id,point().put("version",1.5),UUID.randomUUID().toString()).andExpect(status().isBadRequest());
        location(token,id,point().put("version",1),"short").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mvc.perform(get("/api/v1/devices/"+id).header("Authorization",token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.device.version").value(1))
                .andExpect(jsonPath("$.data.longitude").value(12.1234567));
    }

    @Test void locationRequiresAuthenticatedAccessDedicatedLiveSourceAndActiveScope() throws Exception {
        String token=login(); ObjectNode fields=input(token); String id=create(token,fields);
        mvc.perform(put("/api/v1/live-video-devices/"+id+"/location")
                .header("Idempotency-Key",UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(point().toString())).andExpect(status().isUnauthorized());
        jdbc.update("UPDATE ops_integration_source SET simulated=TRUE WHERE source_id=?",id);
        location(token,id,point(),UUID.randomUUID().toString()).andExpect(status().isBadRequest());
        jdbc.update("UPDATE ops_integration_source SET simulated=FALSE WHERE source_id=?",id);
        jdbc.update("UPDATE app_district SET enabled=FALSE WHERE district_id=?",fields.path("district_id").asText());
        location(token,id,point(),UUID.randomUUID().toString()).andExpect(status().is4xxClientError());
        assertThat(jdbc.queryForObject("SELECT version FROM ops_device WHERE device_id=?",Long.class,id)).isZero();
    }

    private ObjectNode point() {
        return mapper.createObjectNode().put("version",0).put("longitude",12.1234567)
                .put("latitude",-3.7654321).put("coordinate_system","WGS84");
    }

    private org.springframework.test.web.servlet.ResultActions location(String token,String id,ObjectNode input,String key) throws Exception {
        return mvc.perform(put("/api/v1/live-video-devices/"+id+"/location")
                .header("Authorization",token).header("Idempotency-Key",key)
                .contentType(MediaType.APPLICATION_JSON).content(input.toString()));
    }

    @Test void disableAndReenableOnlyAffectCatalogAndSourceAndRetirementIsFinal() throws Exception {
        String token=login(); ObjectNode input=input(token); String id=create(token,input);
        enabled(token,id,0,false).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT enabled FROM ops_integration_source WHERE source_id=?",Boolean.class,id)).isFalse();
        enabled(token,id,1,true).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT enabled FROM ops_integration_source WHERE source_id=?",Boolean.class,id)).isTrue();
        enabled(token,id,2,false).andExpect(status().isOk());
        mvc.perform(delete("/api/v1/devices/"+id).header("Authorization",token).header("Idempotency-Key",UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"version\":3,\"reason\":\"测试退役\"}")).andExpect(status().isOk());
        postDevice(token,input,UUID.randomUUID().toString()).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("DEVICE_RETIRED"));
        enabled(token,id,4,true).andExpect(status().isNotFound());
    }

    @Test void inactiveOrDeletedOrganizationCannotReceiveRegistration() throws Exception {
        String token=login(); ObjectNode input=input(token);
        jdbc.update("UPDATE app_org SET enabled=FALSE WHERE org_id=?",input.path("owner_org_id").asText());
        postDevice(token,input,UUID.randomUUID().toString()).andExpect(status().isBadRequest());
        jdbc.update("UPDATE app_org SET enabled=FALSE,deleted_at=1,deleted_by=(SELECT user_id FROM app_user WHERE account='admin1') WHERE org_id=?",input.path("owner_org_id").asText());
        postDevice(token,input,UUID.randomUUID().toString()).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ops_device WHERE device_no=?",Long.class,input.path("device_no").asText())).isZero();
    }

    @Test void wrongSourceIdentityCannotBeEnabled() throws Exception {
        String token=login(); String id=create(token,input(token));
        jdbc.update("UPDATE ops_integration_source SET simulated=TRUE WHERE source_id=?",id);
        enabled(token,id,0,false).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VIDEO_SOURCE_MISMATCH"));
    }

    @Test void videoCatalogDoesNotOfferOrCreateProtocolCommissionTasks() throws Exception {
        String token=login(); String id=create(token,input(token));
        mvc.perform(get("/api/v1/devices/"+id+"/protocol-status").header("Authorization",token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.connection_state").value("NOT_APPLICABLE"))
                .andExpect(jsonPath("$.data.details.control_supported").value(false));
        mvc.perform(get("/api/v1/commission-tasks/device-information/"+id).header("Authorization",token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.task_supported").value(false));
        mvc.perform(post("/api/v1/commission-tasks").header("Authorization",token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device_id\":\""+id+"\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VIDEO_ONLY_DEVICE"));
    }

    @Test void passiveSourceCannotBeChangedIntoControlProtocolOrEnabledIndependently() throws Exception {
        String token=login(); String id=create(token,input(token));
        mvc.perform(patch("/api/v1/integration-sources/"+id+"/enabled").header("Authorization",token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"enabled\":false,\"reason\":\"测试保护\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VIDEO_REGISTRATION_REQUIRED"));
        String body=mapper.createObjectNode().put("version",0).put("source_code","video-"+id).put("name","不允许更换")
                .put("protocol_code","RADAR_TCP_V3_0_0").put("protocol_version","3.0.0").put("allowed_cidrs","192.0.2.1/32").toString();
        mvc.perform(put("/api/v1/integration-sources/"+id).header("Authorization",token)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VIDEO_REGISTRATION_REQUIRED"));
        assertThat(jdbc.queryForObject("SELECT protocol_code FROM ops_integration_source WHERE source_id=?",String.class,id)).isEqualTo("EO_VIDEO_ONLY_V1");
    }

    @Test void missingActionPermissionAndForeignScopeAreRejected() throws Exception {
        String token=login(); ObjectNode input=input(token); String id=create(token,input);
        jdbc.update("INSERT INTO app_role(role_code,name,description,builtin,enabled,created_at,updated_at,version,system_role) VALUES('ROLE-VIDEO-READ','视频设备只读','',FALSE,TRUE,0,0,0,FALSE)");
        jdbc.update("INSERT INTO app_role_permission(role_code,permission_code,permission_level,menu_enabled) VALUES('ROLE-VIDEO-READ','devices','READ',TRUE)");
        jdbc.update("UPDATE app_user SET role_code='ROLE-VIDEO-READ',scope_mode='ASSIGNED' WHERE account='admin1'");
        jdbc.update("DELETE FROM app_user_data_scope WHERE user_id=(SELECT user_id FROM app_user WHERE account='admin1')");
        postDevice(token,input,UUID.randomUUID().toString()).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/devices/"+id).header("Authorization",token)).andExpect(status().isNotFound());
        input.put("version",0);
        update(token,id,input).andExpect(status().isForbidden());
        location(token,id,point(),UUID.randomUUID().toString()).andExpect(status().isForbidden());
        enabled(token,id,0,false).andExpect(status().isForbidden());
    }

    private org.springframework.test.web.servlet.ResultActions postDevice(String token,ObjectNode input,String key) throws Exception {
        return mvc.perform(post("/api/v1/live-video-devices").header("Authorization",token).header("Idempotency-Key",key)
                .contentType(MediaType.APPLICATION_JSON).content(input.toString()));
    }
    private org.springframework.test.web.servlet.ResultActions update(String token,String id,ObjectNode input) throws Exception {
        return mvc.perform(put("/api/v1/live-video-devices/"+id).header("Authorization",token).header("Idempotency-Key",UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(input.toString()));
    }
    private org.springframework.test.web.servlet.ResultActions enabled(String token,String id,long version,boolean enabled) throws Exception {
        return mvc.perform(patch("/api/v1/devices/"+id+"/enabled").header("Authorization",token).header("Idempotency-Key",UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"version\":"+version+",\"enabled\":"+enabled+",\"reason\":\"测试状态\"}"));
    }
    private String create(String token,ObjectNode input) throws Exception {
        return mapper.readTree(postDevice(token,input,UUID.randomUUID().toString()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data").path("device").path("device_id").asText();
    }
    private ObjectNode input(String token) throws Exception {
        var response=mvc.perform(get("/api/v1/mqtt-brokers/scopes").header("Authorization",token)).andExpect(status().isOk()).andReturn();
        var scope=mapper.readTree(response.getResponse().getContentAsString()).path("data").get(0);
        return mapper.createObjectNode().put("device_no","VIDEO-"+UUID.randomUUID()).put("name","真实光电视频测试")
                .put("owner_org_id",scope.path("org_id").asText()).put("district_id",scope.path("district_id").asText());
    }
    private String login() throws Exception {
        var response=mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"admin1\",\"password\":\"changeme\"}")).andExpect(status().isOk()).andReturn();
        return "Bearer "+mapper.readTree(response.getResponse().getContentAsString()).path("data").path("session_id").asText();
    }
}
