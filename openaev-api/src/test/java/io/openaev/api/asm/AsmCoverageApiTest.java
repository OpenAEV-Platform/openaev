package io.openaev.api.asm;

import static io.openaev.api.asset.AssetOptionsApi.TENANT_ASSET_URI;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.api.asm.dto.AsmCoverageRequestOutput;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
public class AsmCoverageApiTest extends IntegrationTest {
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private VulnerabilityComposer vulnerabilityComposer;
  @Autowired private AsmFindingComposer asmFindingComposer;
  @Autowired private AsmSourceComposer asmSourceComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private EntityManager entityManager;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private MockMvc mvc;

  @Test
  @WithMockUser(autoJoinDefaultTenant = true, withCapabilities = Capability.MANAGE_ASSESSMENT)
  @DisplayName("Cover asset ASM findings")
  void cover() throws Exception {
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
        vulnerabilityComposer.forVulnerability(
            VulnerabilityFixture.createVulnerabilityInput(vulnId));

    // ensure there is a contract for vuln
    injectorContractComposer
        .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
        .withVulnerability(vulnWrapper)
        .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
        .persist();

    entityManager.flush();
    entityManager.clear();

    String output =
        mvc.perform(
                post(
                        TENANT_ASSET_URI + "/{assetId}/asm-findings/cover",
                        Tenant.DEFAULT_TENANT_UUID,
                        endpointWrapper.get().getId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    AsmCoverageRequestOutput asmCoverageRequestOutput =
        objectMapper.readValue(output, AsmCoverageRequestOutput.class);

    assertThat(asmCoverageRequestOutput).isNotNull();
  }
}
