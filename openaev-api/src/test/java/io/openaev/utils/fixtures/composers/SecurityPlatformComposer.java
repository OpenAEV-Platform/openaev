package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.SecurityPlatformRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class SecurityPlatformComposer extends ComposerBase<SecurityPlatform> {
  @Autowired private SecurityPlatformRepository securityPlatformRepository;

  public class Composer extends InnerComposerBase<SecurityPlatform> {
    private final SecurityPlatform securityPlatform;

    public Composer(SecurityPlatform securityPlatform) {
      this.securityPlatform = securityPlatform;
    }

    public Composer withTenant(Tenant tenant) {
      this.securityPlatform.setTenant(tenant);
      return this;
    }

    @Override
    public Composer persist() {
      // An unattributed write fails on the not-null tenant column: a row the test left without a
      // tenant takes the default one. withTenant, or a tenant set on the entity, attributes it.
      if (this.securityPlatform.getTenant() == null) {
        this.securityPlatform.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      }
      securityPlatformRepository.save(this.securityPlatform);
      return this;
    }

    @Override
    public Composer delete() {
      securityPlatformRepository.delete(this.securityPlatform);
      return this;
    }

    @Override
    public SecurityPlatform get() {
      return this.securityPlatform;
    }
  }

  public Composer forSecurityPlatform(SecurityPlatform securityPlatform) {
    this.generatedItems.add(securityPlatform);
    return new Composer(securityPlatform);
  }
}
