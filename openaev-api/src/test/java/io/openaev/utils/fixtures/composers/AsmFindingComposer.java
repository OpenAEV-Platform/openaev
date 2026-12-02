package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.AsmFinding;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AsmFindingRepository;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class AsmFindingComposer extends ComposerBase<AsmFinding> {
  @Autowired private AsmFindingRepository asmFindingRepository;

  public class Composer extends TenantInnerComposerBase<AsmFinding> {
    private final AsmFinding asmFinding;

    private Optional<AsmSourceComposer.Composer> sourceComposer = Optional.empty();

    public Composer(AsmFinding asmFinding) {
      this.asmFinding = asmFinding;
    }

    public Composer withSource(AsmSourceComposer.Composer sourceWrapper) {
      sourceComposer = Optional.of(sourceWrapper);
      asmFinding.setSource(sourceWrapper.get());
      return this;
    }

    @Override
    public Composer persist() {
      Tenant tenant = resolveTenant();
      sourceComposer.ifPresent(composer -> composer.inheritTenant(tenant));
      sourceComposer.ifPresent(AsmSourceComposer.Composer::persist);
      asmFindingRepository.save(asmFinding);
      return this;
    }

    @Override
    public Composer delete() {
      sourceComposer.ifPresent(AsmSourceComposer.Composer::delete);
      asmFindingRepository.delete(asmFinding);
      return this;
    }

    @Override
    public AsmFinding get() {
      return asmFinding;
    }
  }

  public Composer forAsmFinding(AsmFinding asmFinding) {
    this.generatedItems.add(asmFinding);
    return new Composer(asmFinding);
  }
}
