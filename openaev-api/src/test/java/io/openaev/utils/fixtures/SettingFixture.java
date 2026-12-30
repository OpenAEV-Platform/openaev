package io.openaev.utils.fixtures;

import static io.openaev.database.model.TenantSettingKeys.SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL;

import io.openaev.database.model.Setting;
import io.openaev.database.model.Tenant;

public class SettingFixture {

  public static Setting getSocApprovalSetting(String tenantId, boolean required) {
    Setting setting =
        new Setting(SECURITY_COVERAGE_REQUIRE_SOC_APPROVAL.key(), String.valueOf(required));
    setting.setTenant(new Tenant(tenantId));
    return setting;
  }
}
