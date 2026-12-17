package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.CollectorType;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.CollectorTypeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class CollectorTypeComposer extends ComposerBase<CollectorType> {

  @Autowired private CollectorTypeRepository collectorTypeRepository;

  public class Composer extends InnerComposerBase<CollectorType> {

    private CollectorType collectorType;

    public Composer(CollectorType collectorType) {
      this.collectorType = collectorType;
    }

    public Composer withTenant(Tenant tenant) {
      this.collectorType.setTenant(tenant);
      return this;
    }

    @Override
    public Composer persist() {
      // An unattributed write fails on the not-null tenant column: a row the test left without a
      // tenant takes the default one. withTenant, or a tenant set on the entity, attributes it.
      if (this.collectorType.getTenant() == null) {
        this.collectorType.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      }
      String tenantId = this.collectorType.getTenant().getId();
      this.collectorType =
          collectorTypeRepository
              .findByNameAndTenantId(this.collectorType.getName(), tenantId)
              .orElseGet(() -> collectorTypeRepository.save(this.collectorType));
      return this;
    }

    @Override
    public Composer delete() {
      collectorTypeRepository.delete(this.collectorType);
      return this;
    }

    @Override
    public CollectorType get() {
      return this.collectorType;
    }
  }

  public CollectorTypeComposer.Composer forCollectorType(CollectorType collectorType) {
    generatedItems.add(collectorType);
    return new CollectorTypeComposer.Composer(collectorType);
  }
}
