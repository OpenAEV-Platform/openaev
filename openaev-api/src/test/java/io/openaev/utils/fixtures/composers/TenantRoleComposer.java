package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.Role;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.RoleRepository;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class TenantRoleComposer extends ComposerBase<Role> {

  @Autowired private RoleRepository roleRepository;
  @Autowired private EntityManager entityManager;

  public class Composer extends InnerComposerBase<Role> implements TenantInheritor {

    private final Role role;
    private String tenantId = Tenant.DEFAULT_TENANT_UUID;
    private boolean tenantChosen = false;

    public Composer(Role role) {
      this.role = role;
    }

    public TenantRoleComposer.Composer withTenant(Tenant tenant) {
      this.tenantId = tenant.getId();
      this.tenantChosen = true;
      return this;
    }

    /** The role takes the tenant of its group unless the test chose another one for it. */
    @Override
    public void inheritTenant(Tenant parentTenant) {
      if (!tenantChosen && Tenant.DEFAULT_TENANT_UUID.equals(tenantId)) {
        this.tenantId = parentTenant.getId();
      }
    }

    @Override
    public TenantRoleComposer.Composer persist() {
      role.setTenant(entityManager.getReference(Tenant.class, tenantId));
      roleRepository.save(this.role);
      return this;
    }

    @Override
    public TenantRoleComposer.Composer delete() {
      roleRepository.delete(this.role);
      return this;
    }

    @Override
    public Role get() {
      return this.role;
    }
  }

  public TenantRoleComposer.Composer forRole(Role role) {
    generatedItems.add(role);
    return new TenantRoleComposer.Composer(role);
  }
}
