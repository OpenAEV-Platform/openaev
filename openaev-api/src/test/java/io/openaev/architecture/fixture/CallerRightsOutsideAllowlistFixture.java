package io.openaev.architecture.fixture;

import io.openaev.database.model.User;
import io.openaev.service.account.CallerRightsInTenant;
import java.util.function.UnaryOperator;

/**
 * Violates the loader allowlist: loads a user's rights in the ambient tenant without being listed.
 */
public class CallerRightsOutsideAllowlistFixture {

  private final CallerRightsInTenant callerRightsInTenant;

  public CallerRightsOutsideAllowlistFixture(CallerRightsInTenant callerRightsInTenant) {
    this.callerRightsInTenant = callerRightsInTenant;
  }

  public User rightsOf(User user) {
    return callerRightsInTenant.loadInAmbientTenant(user);
  }

  public UnaryOperator<User> rightsAsReference() {
    return callerRightsInTenant::loadInAmbientTenant;
  }
}
