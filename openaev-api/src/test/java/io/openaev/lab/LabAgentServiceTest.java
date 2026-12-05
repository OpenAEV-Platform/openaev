package io.openaev.lab;

import static io.openaev.lab.LabAgentService.LAB_TAG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.EndpointRepository;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import io.openaev.utils.fixtures.AgentFixture;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.composers.AgentComposer;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Lab agent service")
class LabAgentServiceTest extends IntegrationTest {

  private static final String TENANT_ID = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private LabAgentService labAgentService;
  @Autowired private AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  @Autowired private EndpointRepository endpointRepository;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentComposer agentComposer;

  @BeforeEach
  void setUp() {
    endpointComposer.reset();
    agentComposer.reset();
  }

  private Endpoint persistLinuxEndpoint(String hostname, boolean activeAgent) {
    return endpointComposer
        .forEndpoint(
            EndpointFixture.createEndpoint(
                hostname,
                Endpoint.PLATFORM_TYPE.Linux,
                Endpoint.PLATFORM_ARCH.arm64,
                hostname,
                new String[] {"192.168.5.15"}))
        .withAgent(
            agentComposer.forAgent(
                activeAgent
                    ? AgentFixture.createDefaultAgentService()
                    : AgentFixture.createInactiveAgent()))
        .persist()
        .get();
  }

  @Test
  @DisplayName("The agent installer is the platform's, with the service account token")
  void given_aTenant_should_buildThePlatformInstallerWithTheServiceAccountToken() {
    // Arrange
    agentServiceAccountPrivilegeService.ensurePrivilegedUserExists(
        TxCtx.forTenant(TENANT_ID), TENANT_ID);
    entityManager.flush();
    String token =
        agentServiceAccountPrivilegeService.getTokenUserServiceAccountByTenant(TENANT_ID);

    // Act
    String installer = labAgentService.agentInstaller(TENANT_ID);

    // Assert
    assertThat(installer).contains(token).doesNotContain("${OPENAEV_TOKEN}");
  }

  @Nested
  @DisplayName("Registered endpoints")
  class RegisteredEndpoints {

    @Test
    @DisplayName("Only the VMs' endpoints with an active agent")
    void given_activeInactiveAndOtherEndpoints_should_returnTheVmsWithAnActiveAgent() {
      // Arrange
      Endpoint registered = persistLinuxEndpoint("lab-a1-1", true);
      persistLinuxEndpoint("lab-a1-2", false);
      persistLinuxEndpoint("lab-b2-1", true);
      entityManager.flush();
      entityManager.clear();

      // Act
      List<Endpoint> found =
          labAgentService.findRegisteredEndpoints(TENANT_ID, List.of("lab-a1-1", "lab-a1-2"));

      // Assert
      assertThat(found).extracting(Endpoint::getId).containsExactly(registered.getId());
    }
  }

  @Nested
  @DisplayName("Lab tag")
  class LabTag {

    @Test
    @DisplayName("Tags the endpoints lab, once, whatever the number of calls")
    void given_labEndpoints_should_tagThemLabOnce() {
      // Arrange
      Endpoint first = persistLinuxEndpoint("lab-a1-1", true);
      Endpoint second = persistLinuxEndpoint("lab-a1-2", true);
      List<String> ids = List.of(first.getId(), second.getId());
      entityManager.flush();
      entityManager.clear();

      // Act
      labAgentService.tagLab(TENANT_ID, ids);
      labAgentService.tagLab(TENANT_ID, ids);
      entityManager.flush();
      entityManager.clear();

      // Assert
      for (Endpoint endpoint : endpointRepository.findAllByIdInAndTenantId(ids, TENANT_ID)) {
        assertThat(endpoint.getTags()).extracting(Tag::getName).containsOnlyOnce(LAB_TAG);
      }
    }
  }
}
