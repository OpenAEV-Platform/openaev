package io.openaev.asm;

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.*;
import io.openaev.utils.fixtures.AsmFindingFixture;
import io.openaev.utils.fixtures.AsmSourceFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.VulnerabilityFixture;
import io.openaev.utils.fixtures.composers.AsmFindingComposer;
import io.openaev.utils.fixtures.composers.AsmSourceComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.VulnerabilityComposer;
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
  @Autowired private EntityManager entityManager;

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("cover")
  void cover() {
    String vulnId = "vuln-external-id";
    AsmFindingComposer.Composer asmFindingWrapper =
        asmFindingComposer
            .forAsmFinding(AsmFindingFixture.getAsmFindingWithExternalId(vulnId))
            .withSource(asmSourceComposer.forAsmSource(AsmSourceFixture.getDefaultAsmSource()));
    EndpointComposer.Composer endpointWrapper =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpoint())
            .withAsmFinding(asmFindingWrapper)
            .persist();
    vulnerabilityComposer
        .forVulnerability(VulnerabilityFixture.createVulnerabilityInput(vulnId))
        .persist();

    entityManager.flush();
    entityManager.clear();

    List<Inject> injects =
        asmCoverageService.coverAsmFindingsForTarget(
            Tenant.DEFAULT_TENANT_UUID, endpointWrapper.get(), List.of(asmFindingWrapper.get()));

    assertThat(injects).isNotEmpty();
  }
}
