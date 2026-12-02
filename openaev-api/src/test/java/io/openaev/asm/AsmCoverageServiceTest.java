package io.openaev.asm;

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@Transactional
public class AsmCoverageServiceTest extends IntegrationTest {
  @Autowired private AsmCoverageService asmCoverageService;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private VulnerabilityComposer vulnerabilityComposer;
  @Autowired private AsmFindingComposer asmFindingComposer;
  @Autowired private AsmSourceComposer asmSourceComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private EntityManager entityManager;

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("cover")
  void cover() {
    String vulnId = "vuln-external-id";
    injectorContractComposer
        .forInjectorContract(injectorContractFixture.getWellKnownSingleManualContract())
        .persist();
    AsmFindingComposer.Composer asmFindingWrapper =
        asmFindingComposer
            .forAsmFinding(AsmFindingFixture.getAsmFindingWithExternalId(vulnId))
            .withSource(asmSourceComposer.forAsmSource(AsmSourceFixture.getDefaultAsmSource()));
    EndpointComposer.Composer endpointWrapper =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpoint())
            .withAsmFinding(asmFindingWrapper)
            .persist();
    VulnerabilityComposer.Composer vulnWrapper =
        vulnerabilityComposer
            .forVulnerability(VulnerabilityFixture.createVulnerabilityInput(vulnId))
            .persist();

    // ensure there is a contract for vuln
    injectorContractComposer
        .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
        .withVulnerability(vulnWrapper)
        .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
        .persist();

    entityManager.flush();
    entityManager.clear();

    List<Inject> injects =
        asmCoverageService.coverAsmFindingsForTarget(
            Tenant.DEFAULT_TENANT_UUID, endpointWrapper.get(), List.of(asmFindingWrapper.get()));

    assertThat(injects).isNotEmpty();
  }
}
