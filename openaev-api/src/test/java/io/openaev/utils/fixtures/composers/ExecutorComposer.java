package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.Executor;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ExecutorRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class ExecutorComposer extends ComposerBase<Executor> {
  @Autowired private ExecutorRepository executorRepository;

  /**
   * An executor carries its tenant as a plain id, and the fixtures stamp the default tenant. It
   * takes the tenant of the agent composer that persists it unless the test called {@code
   * withTenant} on it, or the entity carries a tenant other than the default one.
   */
  public class Composer extends InnerComposerBase<Executor> implements TenantInheritor {
    private Executor executor;
    private boolean tenantChosen = false;

    public Composer(Executor executor) {
      this.executor = executor;
    }

    public Composer withTenant(Tenant tenant) {
      executor.setTenantId(tenant.getId());
      tenantChosen = true;
      return this;
    }

    @Override
    public void inheritTenant(Tenant parentTenant) {
      if (tenantChosen) {
        return;
      }
      String own = executor.getTenantId();
      if (own == null || Tenant.DEFAULT_TENANT_UUID.equals(own)) {
        executor.setTenantId(parentTenant.getId());
      }
    }

    @Override
    public Composer persist() {
      // The key is assigned, so save merges: the managed copy is the one an agent can reference.
      executor = executorRepository.save(executor);
      return this;
    }

    @Override
    public Composer delete() {
      executorRepository.delete(executor);
      return this;
    }

    @Override
    public Executor get() {
      return this.executor;
    }
  }

  public Composer forExecutor(Executor executor) {
    generatedItems.add(executor);
    return new Composer(executor);
  }
}
