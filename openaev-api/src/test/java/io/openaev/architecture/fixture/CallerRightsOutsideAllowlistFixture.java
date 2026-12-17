package io.openaev.architecture.fixture;

import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.service.account.CallerRightsInTenant;
import java.util.function.UnaryOperator;

/** Violates the loader allowlist: loads a user's rights in a tenant without being listed. */
public class CallerRightsOutsideAllowlistFixture {

  private final CallerRightsInTenant callerRightsInTenant;

  public CallerRightsOutsideAllowlistFixture(CallerRightsInTenant callerRightsInTenant) {
    this.callerRightsInTenant = callerRightsInTenant;
  }

  public User rightsOf(User user) {
    return callerRightsInTenant.loadIn(user, Tenant.DEFAULT_TENANT_UUID);
  }

  public UnaryOperator<User> rightsAsReference() {
    return user -> callerRightsInTenant.loadIn(user, Tenant.DEFAULT_TENANT_UUID);
  }
}
