package db.migration;

import java.util.ArrayList;
import java.util.UUID;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Ordinary accounts, including un-delegated units, use exact OWN_ORG. No role grants change. */
public class V202611020001__frontend_own_organization_scope extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 2026110201; }

    @Override public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        var users = new ArrayList<String[]>();
        try (var query = connection.prepareStatement("""
                SELECT u.user_id,u.scope_mode,u.scope_org_rule FROM app_user u
                WHERE u.deleted_at IS NULL AND u.scope_mode <> 'NONE'
                  AND u.role_code NOT IN ('ROLE-ADMIN','ROLE-BACKEND')
                  AND NOT (u.user_id='automation-rule-runner' AND u.role_code='ROLE-AUTOMATION')
                  AND (u.scope_mode <> 'ASSIGNED' OR u.scope_org_rule IS NULL OR u.scope_org_rule <> 'OWN_ORG'
                    OR EXISTS(SELECT 1 FROM app_user_data_scope s WHERE s.user_id=u.user_id
                        AND (u.org_id IS NULL OR s.org_id <> u.org_id)))
                ORDER BY u.user_id
                """); var rows = query.executeQuery()) {
            while (rows.next()) users.add(new String[]{rows.getString(1),rows.getString(2),rows.getString(3)});
        }
        long now = System.currentTimeMillis();
        try (var update = connection.prepareStatement("""
                    UPDATE app_user SET scope_mode='ASSIGNED',scope_org_rule='OWN_ORG',
                    permission_version=permission_version+1,version=version+1,updated_at=? WHERE user_id=?
                    """);
             var oldScopes = connection.prepareStatement("SELECT org_id,district_id FROM app_user_data_scope WHERE user_id=? ORDER BY org_id,district_id");
             var delete = connection.prepareStatement("DELETE FROM app_user_data_scope WHERE user_id=?");
             var insert = connection.prepareStatement("""
                    INSERT INTO app_user_data_scope(user_id,org_id,district_id)
                    SELECT u.user_id,o.org_id,d.district_id FROM app_user u
                    JOIN app_org o ON o.org_id=u.org_id AND o.deleted_at IS NULL
                    CROSS JOIN app_district d WHERE u.user_id=?
                    """);
             var sessions = connection.prepareStatement("UPDATE app_session SET expire_at=0 WHERE user_id=? AND expire_at>0");
             var previews = connection.prepareStatement("UPDATE app_org_delegation_preview SET consumed=TRUE WHERE org_id=(SELECT org_id FROM app_user WHERE user_id=?) AND consumed=FALSE");
             var audit = connection.prepareStatement("""
                    INSERT INTO audit_log(audit_id,user_id,account,action,object_type,object_id,detail,occurred_at,ip,module_code,result)
                    VALUES(?,NULL,'SYSTEM','frontend_own_org_policy_changed','user',?,? ,?,'','users','SUCCESS')
                    """)) {
            for (String[] previous : users) {
                String id = previous[0];
                var grants = new ArrayList<java.util.Map<String,String>>();
                oldScopes.setString(1,id);
                try (var rows = oldScopes.executeQuery()) {
                    while (rows.next()) grants.add(java.util.Map.of("org_id",rows.getString(1),"district_id",rows.getString(2)));
                }
                update.setLong(1,now); update.setString(2,id); update.executeUpdate();
                delete.setString(1,id); delete.executeUpdate();
                insert.setString(1,id); insert.executeUpdate();
                sessions.setString(1,id); sessions.executeUpdate();
                previews.setString(1,id); previews.executeUpdate();
                audit.setString(1,UUID.randomUUID().toString()); audit.setString(2,id);
                audit.setString(3,new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of(
                        "policy","FRONTEND_OWN_ORG_V1", "from_scope_mode",previous[1],
                        "from_scope_org_rule",previous[2]==null?"":previous[2], "from_grants",grants,
                        "to","OWN_ORG", "note","业务范围统一为精确本单位；原角色、动作权限及业务历史保留")));
                audit.setLong(4,now); audit.executeUpdate();
            }
        }
    }
}
