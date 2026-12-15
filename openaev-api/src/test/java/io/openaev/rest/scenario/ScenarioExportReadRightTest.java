package io.openaev.rest.scenario;

import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_EXPORT_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_EXPORT_URI;
import static io.openaev.utils.ExportFileNameUtils.SCENARIO_ENTRY;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.ZipUtils;
import io.openaev.utils.fixtures.GrantFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.GrantComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * The scenario export requires the read right on the scenario: the assessment read capability of
 * its tenant, or a grant of observer or higher on that scenario. Both URL forms are covered: the
 * tenant-prefixed route and the non-prefixed route, whose scope is the caller's only tenant.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = false)
@DisplayName("Scenario export: the read right on the scenario")
class ScenarioExportReadRightTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private GrantComposer grantComposer;
  @Autowired private ScenarioRepository scenarioRepository;
  @Autowired private TenantScopedTransaction tenantTx;

  @BeforeEach
  void resetComposers() {
    scenarioComposer.reset();
    tenantGroupComposer.reset();
    grantComposer.reset();
  }

  @Nested
  @DisplayName("A member of the tenant with no scenario capability")
  class MemberWithoutCapability {

    private String tenantId;
    private Scenario granted;
    private Scenario notGranted;

    @BeforeEach
    void seed() throws Exception {
      tenantId = tenantHelper.createTenantWithCurrentUser("scenario-export-member").getId();
      Tenant tenant = new Tenant(tenantId);
      granted = scenarioIn(tenant);
      notGranted = scenarioIn(tenant);
      grantThroughTenantGroup(
          tenant, GrantFixture.getGrantForScenario(granted, Grant.GRANT_TYPE.OBSERVER));
    }

    @ParameterizedTest(name = "tenant-prefixed route: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("given no grant on the scenario, should refuse the export")
    void given_noGrantOnScenario_should_refuseExport(boolean tenantPrefixed) throws Exception {
      // Arrange
      assertThat(existsInTenant(tenantId, notGranted.getId())).isTrue();

      // Act
      MockHttpServletResponse response = export(tenantPrefixed, tenantId, notGranted.getId());

      // Assert
      assertThat(response.getStatus()).isEqualTo(403);
      assertNoArchive(response);
    }

    @ParameterizedTest(name = "tenant-prefixed route: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("given an observer grant on the scenario, should export it")
    void given_observerGrantOnScenario_should_exportScenario(boolean tenantPrefixed)
        throws Exception {
      // Arrange
      String scenarioId = granted.getId();

      // Act
      MockHttpServletResponse response = export(tenantPrefixed, tenantId, scenarioId);

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertExportCarries(response, granted);
    }
  }

  @Nested
  @DisplayName("A holder of the assessment read capability")
  class CapabilityHolder {

    @ParameterizedTest(name = "tenant-prefixed route: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("given no grant on the scenario, should export it")
    void given_assessmentReadCapability_should_exportScenario(boolean tenantPrefixed)
        throws Exception {
      // Arrange
      String tenantId =
          tenantHelper
              .createTenantWithCapabilities(
                  "scenario-export-reader", Set.of(Capability.ACCESS_ASSESSMENT))
              .getId();
      Scenario scenario = scenarioIn(new Tenant(tenantId));
      testUserHolder.refreshSecurityContext();

      // Act
      MockHttpServletResponse response = export(tenantPrefixed, tenantId, scenario.getId());

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertExportCarries(response, scenario);
    }
  }

  @Nested
  @DisplayName("A member of another tenant")
  class MemberOfOtherTenant {

    @ParameterizedTest(name = "tenant-prefixed route: {0}, status {1}, error {2}")
    @CsvSource({"true, 403, TENANT_ACCESS_DENIED", "false, 404, ${json-unit.any-string}"})
    @DisplayName("given the assessment read capability in its own tenant, should not export")
    void given_memberOfOtherTenant_should_notExportScenario(
        boolean tenantPrefixed, int expectedStatus, String expectedError) throws Exception {
      // Arrange
      String tenantA = tenantHelper.createTenant("scenario-export-owner").getId();
      tenantHelper.detachCurrentUserFromTenant(tenantA);
      tenantHelper.createTenantWithCapabilities(
          "scenario-export-other", Set.of(Capability.ACCESS_ASSESSMENT));
      Scenario scenario = scenarioIn(new Tenant(tenantA));
      testUserHolder.refreshSecurityContext();
      assertThat(existsInTenant(tenantA, scenario.getId())).isTrue();

      // Act
      MockHttpServletResponse response = export(tenantPrefixed, tenantA, scenario.getId());

      // Assert
      assertThat(response.getStatus()).isEqualTo(expectedStatus);
      assertThatJson(response.getContentAsString()).node("message").isEqualTo(expectedError);
      assertNoArchive(response);
    }
  }

  private Scenario scenarioIn(Tenant tenant) {
    Scenario scenario = ScenarioFixture.createDefaultCrisisScenario();
    scenarioComposer.forScenario(scenario).withTenant(tenant).persist();
    entityManager.flush();
    entityManager.clear();
    return scenario;
  }

  private void grantThroughTenantGroup(Tenant tenant, Grant grant) {
    Group group = TenantGroupFixture.getGroup("Scenario export observers");
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    tenantGroupComposer
        .forGroup(group)
        .withTenant(tenant)
        .withGrant(grantComposer.forGrant(grant))
        .persist();
    entityManager.flush();
    entityManager.clear();
    testUserHolder.refreshSecurityContext();
  }

  private MockHttpServletResponse export(boolean tenantPrefixed, String tenantId, String scenarioId)
      throws Exception {
    return mvc.perform(
            tenantPrefixed
                ? get(TENANT_SCENARIO_EXPORT_URI, tenantId, scenarioId)
                : get(SCENARIO_EXPORT_URI, scenarioId))
        .andReturn()
        .getResponse();
  }

  private boolean existsInTenant(String tenantId, String scenarioId) {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(tenantId), () -> scenarioRepository.findById(scenarioId).isPresent());
  }

  private static void assertNoArchive(MockHttpServletResponse response) throws IOException {
    try (ZipInputStream archive =
        new ZipInputStream(new ByteArrayInputStream(response.getContentAsByteArray()))) {
      assertThat(archive.getNextEntry()).isNull();
    }
  }

  private static void assertExportCarries(MockHttpServletResponse response, Scenario scenario)
      throws Exception {
    String json =
        ZipUtils.getZipEntry(
            response.getContentAsByteArray(), SCENARIO_ENTRY, ZipUtils::streamToString);
    assertThatJson(json).node("scenario_information.scenario_id").isEqualTo(scenario.getId());
  }
}
