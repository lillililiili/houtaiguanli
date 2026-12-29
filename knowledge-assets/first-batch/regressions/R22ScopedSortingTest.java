package com.uav.lowaltitude.modules.directory.api;

/**
 * Keep the existing parameterized HTTP sorting test and its assertions. Its October fixture
 * predates the requirement that an ordinary account have an explicit current organization.
 */
class R22ScopedSortingTest extends DeviceMaintenanceCaseApiTest {
    @Override
    String user(String user, String role, String organization, String area) {
        String token = super.user(user, role, organization, area);
        jdbc.update("UPDATE app_user SET org_id=? WHERE user_id=?", organization, user);
        return token;
    }
}
