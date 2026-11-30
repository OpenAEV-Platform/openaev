package io.openaev.utils.fixtures;

import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tenant;

public class SecurityPlatformFixture {
  public static SecurityPlatform createDefault(String name, String type) {
    SecurityPlatform edr = new SecurityPlatform();
    edr.setSecurityPlatformType(SecurityPlatform.SECURITY_PLATFORM_TYPE.valueOf(type));
    edr.setName(name);
    edr.setDescription("I don't see anything, hear anything, say anything");
    // assets is tenant-active: the row is stamped with the default tenant, and a test that needs
    // another tenant sets it on the result.
    edr.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    return edr;
  }
}
