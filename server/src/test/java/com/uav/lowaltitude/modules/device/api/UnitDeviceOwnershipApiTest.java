package com.uav.lowaltitude.modules.device.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceRepository;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceBusinessScopeRepository;
import com.uav.lowaltitude.modules.device.infrastructure.DeviceMaintenanceRepository;
import com.uav.lowaltitude.modules.disposal.application.DirectDisposalAccess;
import com.uav.lowaltitude.modules.disposal.application.DisposalExecutionGateway;
import com.uav.lowaltitude.modules.identity.domain.AccessDecision;
import com.uav.lowaltitude.modules.identity.domain.ScopeMode;
import com.uav.lowaltitude.platform.security.AuthUser;
import com.uav.lowaltitude.platform.security.AuthContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Legacy ALL/multi-unit scopes must not confer ownership of another unit's devices. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class UnitDeviceOwnershipApiTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder passwords;
    @Autowired DeviceRepository devices;
    @Autowired DeviceBusinessScopeRepository incidents;
    @Autowired DeviceMaintenanceRepository maintenance;
    @Autowired DirectDisposalAccess execution;
    @Autowired DisposalExecutionGateway gateway;
    String org, other, child, user, role, inside, outside, nested, district;

    @BeforeEach void fixture() {
        String tag=UUID.randomUUID().toString().substring(0,8);
        org="device-owner-a-"+tag; other="device-owner-b-"+tag; child="device-owner-c-"+tag;
        user="device-owner-user-"+tag; role="device-owner-role-"+tag;
        for(String id:new String[]{org,other,child})
            jdbc.update("INSERT INTO app_org(org_id,org_code,name,parent_id,enabled,created_at,updated_at,version) VALUES(?,?,?,?,true,0,0,0)",id,id,id,id.equals(child)?org:null);
        jdbc.update("INSERT INTO app_role(role_code,name,description,builtin,enabled,created_at,updated_at,version,owner_org_id,name_scope) VALUES(?,?,'',false,true,0,0,0,?,?)",role,role,org,org);
        jdbc.update("INSERT INTO app_role_permission(role_code,permission_code,permission_level,menu_enabled) VALUES(?,'devices','OP',true)",role);
        jdbc.update("INSERT INTO app_user(user_id,account,name,org_id,role_code,status,password_hash,fail_count,scope_mode,must_change_password,permission_version,created_at,updated_at,version) VALUES(?,?,?,?,?,'ACTIVE',?,0,'ALL',false,0,0,0,0)",user,user,user,org,role,passwords.encode("DeviceOwner#2026"));
        district=jdbc.queryForObject("SELECT district_id FROM app_district WHERE enabled=TRUE ORDER BY district_id FETCH FIRST 1 ROWS ONLY",String.class);
        for(String id:new String[]{org,other,child})
            jdbc.update("INSERT INTO app_user_data_scope(user_id,org_id,district_id) VALUES(?,?,?)",user,id,district);
        inside=device("DEV-MOCK-001"); outside=device("DEV-MOCK-002"); nested=device("DEV-MOCK-003");
        for(String[] item:new String[][]{{inside,org},{outside,other},{nested,child}}) {
            jdbc.update("DELETE FROM device_business_scope WHERE ops_device_id=?",item[0]);
            jdbc.update("INSERT INTO device_business_scope(ops_device_id,owner_org_id,district_id,created_at,updated_at) VALUES(?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",item[0],item[1],district);
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false,ALL", "false,false,ASSIGNED", "false,true,ASSIGNED", "true,true,ASSIGNED"})
    void frontendDeviceListDetailAndCommandCannotEscapeOwnUnit(boolean administrator,boolean managed,String scope) throws Exception {
        jdbc.update("UPDATE app_user SET scope_mode=?,scope_org_rule=? WHERE user_id=?",scope,
                "ALL".equals(scope)?null:managed?"OWN_ORG":"OWN_ORG_TREE",user);
        if(managed) {
            jdbc.update("INSERT INTO app_org_delegation(org_id,administrator_user_id,version,created_at,updated_at) VALUES(?,?,0,0,0)",org,administrator?user:null);
            jdbc.update("INSERT INTO app_org_permission(org_id,permission_code,permission_level,menu_enabled) VALUES(?,'devices','OP',true)",org);
        }
        if(administrator) {
            // Administrator inherits the unit ceiling even with no personal device grant.
            jdbc.update("DELETE FROM app_role_permission WHERE role_code=?",role);
        }
        String bearer=login();
        mvc.perform(get("/api/v1/devices").param("size","1").header("Authorization",bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].device_id").value(inside));
        mvc.perform(get("/api/v1/devices/overview").header("Authorization",bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(get("/api/v1/devices/"+inside).header("Authorization",bearer)).andExpect(status().isOk());
        for(String foreign:new String[]{outside,nested}) {
            mvc.perform(get("/api/v1/devices/"+foreign).header("Authorization",bearer)).andExpect(status().isNotFound());
            mvc.perform(get("/api/v1/devices/"+foreign+"/protocol-status").header("Authorization",bearer)).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/devices/"+foreign+"/commands/countermeasure-4ch")
                    .header("Authorization",bearer).header("Idempotency-Key",UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"authorization_id\":\"ownership-test\",\"action\":\"SET_MASK\",\"mask\":0,\"reason\":\"跨单位拒绝测试\"}"))
                    .andExpect(status().isNotFound());
        }
    }

    @ParameterizedTest @CsvSource({"ALL", "ASSIGNED"})
    void explicitExecutorAndVideoScopeRecheckCurrentOwnershipWithoutSession(String scope) {
        jdbc.update("UPDATE app_user SET scope_mode=? WHERE user_id=?",scope,user);
        AuthUser actor=actor(scope);
        assertThat(devices.findForActor(inside,actor)).isNotNull();
        assertThat(devices.canDeleteInScope(inside,user,scope)).isTrue();
        assertThat(execution.eligibleExecutor(null,user,inside)).isNotNull();
        for(String foreign:new String[]{outside,nested}) {
            assertThat(devices.findForActor(foreign,actor)).isNull();
            assertThat(devices.canDeleteInScope(foreign,user,scope)).isFalse();
            assertThat(execution.eligibleExecutor(null,user,foreign)).isNull();
        }
        jdbc.update("UPDATE device_business_scope SET owner_org_id=? WHERE ops_device_id=?",other,inside);
        assertThat(execution.eligibleExecutor(null,user,inside)).isNull();
        assertThat(devices.canDeleteInScope(inside,user,scope)).isFalse();
        jdbc.update("UPDATE device_business_scope SET owner_org_id=? WHERE ops_device_id=?",org,inside);
        jdbc.update("UPDATE app_user SET org_id=? WHERE user_id=?",other,user);
        assertThat(devices.findForActor(inside,actor)).isNull();
        assertThat(execution.eligibleExecutor(null,user,inside)).isNull();
    }

    @Test void incidentAndMaintenanceProjectionsRespectDeviceOwnerForLegacyAllScope() {
        AccessDecision access=new AccessDecision(user,ScopeMode.ALL);
        for(String id:new String[]{inside,outside,nested}) {
            String incident=UUID.randomUUID().toString(), task=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO device_incident(incident_id,device_id,incident_no,incident_type,severity,stage,detected_at,reason,simulated) VALUES(?,?,?,'LINK_DEGRADED','HIGH','PENDING',0,'归属测试',true)",incident,id,incident);
            jdbc.update("INSERT INTO ops_device_maintenance_task(task_id,device_id,device_no,device_name,reason,simulated,status,active_key,reported_by,reported_by_name,reported_at,version,workflow_version,workflow_state,workflow_source_mode,workflow_source_id) SELECT ?,device_id,device_no,name,'归属测试',simulated,'PENDING',?,?,?,0,1,2,'PENDING',source_mode,source_id FROM ops_device WHERE device_id=?",task,task,user,user,id);
            assertThat(incidents.findIncident(incident,access)!=null).isEqualTo(id.equals(inside));
            assertThat(maintenance.find(task,actor("ALL"))!=null).isEqualTo(id.equals(inside));
        }
    }

    @Test void missingDeviceMappingOrUserOrganizationNeverGrantsAccess() {
        jdbc.update("DELETE FROM device_business_scope WHERE ops_device_id=?",inside);
        assertThat(devices.findForActor(inside,actor("ALL"))).isNull();
        assertThat(devices.canDeleteInScope(inside,user,"ALL")).isFalse();
        jdbc.update("UPDATE app_user SET org_id=NULL WHERE user_id=?",user);
        assertThat(devices.findForActor(outside,actor("ALL"))).isNull();
    }

    @ParameterizedTest @CsvSource({"ROLE-ADMIN", "ROLE-BACKEND"})
    void platformKeepsOriginalScopeAndCurrentIdentityCannotBeSpoofed(String platformRole) {
        jdbc.update("UPDATE app_user SET role_code=? WHERE user_id=?",platformRole,user);
        AuthUser platform=new AuthUser(user,user,user,platformRole,0,false,"ALL");
        assertThat(devices.findForActor(outside,platform)).isNotNull();
        assertThat(devices.canDeleteInScope(outside,user,"ALL")).isTrue();
        jdbc.update("UPDATE app_user SET role_code=? WHERE user_id=?",role,user);
        assertThat(devices.findForActor(outside,platform)).isNull();
        assertThat(devices.canDeleteInScope(outside,user,"ALL")).isFalse();
    }

    @Test void rulePrincipalAndSessionlessReceiptReadRetainTheirExistingPaths() {
        AuthUser system=new AuthUser("automation-rule-runner","automation-rule","自动规则","ROLE-AUTOMATION",0,false,"ALL");
        assertThat(devices.findForActor(outside,system)).isNotNull();
        assertThat(devices.findForActor(outside,null)).isNull();
        assertThat(AuthContext.get()).isNull();
        assertThat(devices.find(outside)).isNotNull();
    }

    @Test void authorizationRequestCannotReserveAnotherUnitsDevice() {
        AuthContext.set(actor("ALL"));
        try {
            assertThat(gateway.requestBlockReason(inside)).isNull();
            assertThat(gateway.requestBlockReason(outside)).isNotNull();
            assertThat(gateway.requestBlockReason(nested)).isNotNull();
        } finally { AuthContext.clear(); }
    }

    private AuthUser actor(String scope) { return new AuthUser(user,user,user,role,0,false,scope); }
    private String device(String no) { return jdbc.queryForObject("SELECT device_id FROM ops_device WHERE device_no=?",String.class,no); }
    private String login() throws Exception {
        return "Bearer "+json.readTree(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.createObjectNode().put("account",user).put("password","DeviceOwner#2026").put("client_type","FRONTEND").toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data").path("session_id").asText();
    }
}
