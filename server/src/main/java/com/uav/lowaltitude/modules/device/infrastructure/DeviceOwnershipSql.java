package com.uav.lowaltitude.modules.device.infrastructure;

import java.util.Map;

/** Device ownership is an additional boundary, independent of legacy business-data scopes. */
final class DeviceOwnershipSql {
    private DeviceOwnershipSql() { }

    /** deviceIdSql is a repository-owned column expression, never request input. */
    static String forActor(String deviceIdSql, String userId, Map<String,Object> parameters) {
        if (userId == null || userId.isBlank()) return " AND 1=0";
        parameters.put("device_owner_actor", userId);
        // Read the current account and mapping also for sessionless queued commands. Do not infer
        // ownership from names, districts, descendants or a stale ALL/ASSIGNED scope snapshot.
        // Platform identities and the non-login rule principal retain their separate policies.
        return " " + """
                 AND EXISTS (SELECT 1 FROM app_user device_actor
                     WHERE device_actor.user_id=:device_owner_actor
                     AND (device_actor.role_code IN ('ROLE-ADMIN','ROLE-BACKEND')
                         OR (device_actor.user_id='automation-rule-runner' AND device_actor.role_code='ROLE-AUTOMATION')
                         OR EXISTS (SELECT 1 FROM device_business_scope owned_device
                             JOIN app_org owned_org ON owned_org.org_id=owned_device.owner_org_id
                                 AND owned_org.enabled=TRUE AND owned_org.deleted_at IS NULL
                             JOIN app_district owned_district ON owned_district.district_id=owned_device.district_id
                                 AND owned_district.enabled=TRUE
                             WHERE owned_device.ops_device_id=%s
                                 AND owned_device.owner_org_id=device_actor.org_id)))
                """.formatted(deviceIdSql);
    }
}
