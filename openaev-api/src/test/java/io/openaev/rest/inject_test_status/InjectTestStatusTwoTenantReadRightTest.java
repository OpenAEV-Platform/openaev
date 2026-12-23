package io.openaev.rest.inject_test_status;

import static io.openaev.rest.inject_test_status.InjectTestStatusReadRightTest.STATUS_ID_FIELD;
import static io.openaev.rest.inject_test_status.InjectTestStatusReadRightTest.TEST_STATUS_PATH;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.InjectTestStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.InjectTestStatusRepository;
import io.openaev.rest.inject_test_status.InjectTestStatusReadRightTest.Parent;
import io.openaev.rest.inject_test_status.InjectTestStatusReadRightTest.UrlForm;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectTestStatusFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectTestStatusComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * A member of the default tenant and of a tenant B holds a read right in the default tenant and
 * reads a test status of tenant B. On the plain route the scope names both tenants, so the request
 * loads the caller's roles of both and the right is decided in the tenant of the inject; on the
 * route of tenant B the request loads the roles of B only. Every right the caller holds comes from
 * the arrangement of the test.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Reading a test status of tenant B takes the read right in tenant B")
class InjectTestStatusTwoTenantReadRightTest extends IntegrationTest {

  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";

  @Autowired private MockMvc mvc;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TenantScopedTransaction tenantScopedTransaction;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private ExerciseComposer simulationComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectTestStatusComposer injectTestStatusComposer;
  @Autowired private InjectTestStatusRepository injectTestStatusRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  /** Tenant B, of which the caller is a member, and a test status of an inject of B. */
  private record TenantB(String id, String testId) {}

  @BeforeEach
  void resetComposers() {
    simulationComposer.reset();
    scenarioComposer.reset();
    injectComposer.reset();
    injectTestStatusComposer.reset();
  }

  static Stream<Arguments> readRightsInDefaultTenant() {
    return InjectTestStatusReadRightTest.rows(Capability.ACCESS_ASSESSMENT, Capability.BYPASS);
  }

  @Nested
  @DisplayName("As a member of two tenants")
  class AsMemberOfTwoTenants {

    @ParameterizedTest(name = "{0} in the default tenant on the {1} route, {2}")
    @MethodSource(
        "io.openaev.rest.inject_test_status.InjectTestStatusTwoTenantReadRightTest#readRightsInDefaultTenant")
    @WithMockUser(autoJoinDefaultTenant = true)
    @DisplayName(
        "given the read right only in the other tenant, should refuse the test status of tenant B")
    void given_readRightOnlyInOtherTenant_should_refuseTestStatusOfTenantB(
        Capability capability, Parent parent, UrlForm form) throws Exception {
      // Arrange
      holdRightInTenant(Tenant.DEFAULT_TENANT_UUID, capability);
      TenantB tenantB = tenantBWithTestStatus(parent);
      assertThat(testStatusExists(tenantB.testId(), tenantB.id()))
          .as("witness: the test status exists")
          .isTrue();

      // Act
      MockHttpServletResponse response = readInTenantB(parent, form, tenantB);

      // Assert
      assertThat(response.getStatus()).as("status of the read").isEqualTo(403);
      assertThat(response.getContentAsString()).doesNotContain(STATUS_ID_FIELD);
    }

    @ParameterizedTest(name = "{0} in both tenants on the {1} route, {2}")
    @MethodSource(
        "io.openaev.rest.inject_test_status.InjectTestStatusTwoTenantReadRightTest#readRightsInDefaultTenant")
    @WithMockUser(autoJoinDefaultTenant = true)
    @DisplayName("given the read right in tenant B, should return the test status of tenant B")
    void given_readRightInTenantB_should_returnTestStatusOfTenantB(
        Capability capability, Parent parent, UrlForm form) throws Exception {
      // Arrange
      holdRightInTenant(Tenant.DEFAULT_TENANT_UUID, capability);
      TenantB tenantB = tenantBWithTestStatus(parent);
      holdRightInTenant(tenantB.id(), capability);

      // Act
      MockHttpServletResponse response = readInTenantB(parent, form, tenantB);

      // Assert
      assertThat(response.getStatus()).as("status of the read").isEqualTo(200);
      assertThatJson(response.getContentAsString())
          .node(STATUS_ID_FIELD)
          .isEqualTo(tenantB.testId());
    }
  }

  // -- HELPERS --

  private void holdRightInTenant(String tenantId, Capability capability) {
    tenantHelper.grantCapabilitiesInTenant(tenantId, Set.of(capability));
    testUserHolder.refreshSecurityContext();
  }

  private TenantB tenantBWithTestStatus(Parent parent) throws Exception {
    String tenantId = tenantHelper.createTenantWithCurrentUser("read-right-b").getId();
    AtomicReference<String> testId = new AtomicReference<>();
    rowTenantScope.write(tenantId, () -> testId.set(seedTestStatus(parent, tenantId)));
    RowTenantScope.flushPendingWrites(entityManager);
    return new TenantB(tenantId, testId.get());
  }

  /** Returns the id of the test status of an inject of a new parent of the tenant. */
  private String seedTestStatus(Parent parent, String tenantId) {
    Tenant tenant = new Tenant(tenantId);
    InjectTestStatusComposer.Composer testStatus =
        injectTestStatusComposer.forInjectTestStatus(
            InjectTestStatusFixture.createSuccessInjectStatus());
    InjectComposer.Composer inject =
        injectComposer
            .forInject(
                InjectFixture.getInjectForEmailContract(
                    injectorContractFixture.getWellKnownSingleEmailContract(tenantId)))
            .withTenant(tenant)
            .withInjectTestStatus(testStatus);
    inject.persist();
    testStatus.persist();
    if (parent == Parent.SIMULATION) {
      simulationComposer
          .forExercise(ExerciseFixture.createDefaultExercise())
          .withTenant(tenant)
          .withInject(inject)
          .persist();
    } else {
      scenarioComposer
          .forScenario(ScenarioFixture.getScenario())
          .withTenant(tenant)
          .withInject(inject)
          .persist();
    }
    return testStatus.get().getId();
  }

  /** Reads the row in the tenant that owns it, after the pending writes reach the database. */
  private boolean testStatusExists(String testId, String ownerTenantId) {
    entityManager.flush();
    entityManager.clear();
    return tenantScopedTransaction.executeOnCurrentTransaction(
        TxCtx.forTenant(ownerTenantId),
        () ->
            injectTestStatusRepository
                .findById(testId)
                .map(InjectTestStatus::getInject)
                .isPresent());
  }

  /** The plain route with a scope of both tenants, or the route of tenant B. */
  private MockHttpServletResponse readInTenantB(Parent parent, UrlForm form, TenantB tenantB)
      throws Exception {
    var request =
        form == UrlForm.PLAIN
            ? get(parent.uri + TEST_STATUS_PATH, tenantB.testId())
                .header(TENANT_IDS_HEADER, Tenant.DEFAULT_TENANT_UUID + "," + tenantB.id())
            : get(parent.tenantUri + TEST_STATUS_PATH, tenantB.id(), tenantB.testId());
    return mvc.perform(request).andReturn().getResponse();
  }
}
