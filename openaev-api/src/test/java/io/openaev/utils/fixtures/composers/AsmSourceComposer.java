package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.AsmSource;
import io.openaev.database.repository.AsmSourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class AsmSourceComposer extends ComposerBase<AsmSource> {
  @Autowired private AsmSourceRepository asmSourceRepository;

  public class Composer extends TenantInnerComposerBase<AsmSource> {
    private final AsmSource asmSource;

    public Composer(AsmSource asmSource) {
      this.asmSource = asmSource;
    }

    @Override
    public Composer persist() {
      asmSourceRepository.save(asmSource);
      return this;
    }

    @Override
    public Composer delete() {
      asmSourceRepository.delete(asmSource);
      return this;
    }

    @Override
    public AsmSource get() {
      return asmSource;
    }
  }

  public Composer forAsmSource(AsmSource asmSource) {
    this.generatedItems.add(asmSource);
    return new Composer(asmSource);
  }
}
