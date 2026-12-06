package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.Tenant;
import io.openaev.database.model.lab.LabRun;
import io.openaev.database.repository.LabRunRepository;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class LabRunComposer extends ComposerBase<LabRun> {
  @Autowired private LabRunRepository labRunRepository;

  public class Composer extends TenantInnerComposerBase<LabRun> {
    private final LabRun labRun;
    private InjectComposer.Composer injectComposer;
    private final List<EndpointComposer.Composer> endpointComposers = new ArrayList<>();

    public Composer(LabRun labRun) {
      this.labRun = labRun;
    }

    public Composer withInject(InjectComposer.Composer injectComposer) {
      this.injectComposer = injectComposer;
      this.labRun.setInject(injectComposer.get());
      return this;
    }

    public Composer withAsset(EndpointComposer.Composer endpointComposer) {
      endpointComposers.add(endpointComposer);
      this.labRun.getAssets().add(endpointComposer.get());
      return this;
    }

    @Override
    public Composer persist() {
      Tenant tenant = resolveTenant();
      if (injectComposer != null) {
        injectComposer.inheritTenant(tenant);
        injectComposer.persist();
      }
      endpointComposers.forEach(composer -> composer.inheritTenant(tenant));
      endpointComposers.forEach(EndpointComposer.Composer::persist);
      labRunRepository.save(labRun);
      return this;
    }

    @Override
    public Composer delete() {
      labRunRepository.delete(labRun);
      endpointComposers.forEach(EndpointComposer.Composer::delete);
      if (injectComposer != null) {
        injectComposer.delete();
      }
      return this;
    }

    @Override
    public LabRun get() {
      return this.labRun;
    }
  }

  public Composer forLabRun(LabRun labRun) {
    generatedItems.add(labRun);
    return new Composer(labRun);
  }
}
