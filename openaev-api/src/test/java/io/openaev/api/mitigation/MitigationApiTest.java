package io.openaev.api.mitigation;

import static io.openaev.api.mitigation.MitigationApi.MITIGATION_URI;
import static io.openaev.api.mitigation.MitigationApi.TENANT_MITIGATION_URI;
import static io.openaev.api.mitigation.MitigationMapper.copyContent;
import static io.openaev.config.TenantUriUtils.TENANT_ID_PATH_VARIABLE;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.MitigationInputFixture.createDefaultMitigationInput;
import static io.openaev.utils.fixtures.MitigationInputFixture.createMitigationInput;
import static io.openaev.utils.fixtures.MitigationInputFixture.createMitigationUpdateInput;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.openaev.IntegrationTest;
import io.openaev.api.mitigation.dto.MitigationUpsertInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.MitigationRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * A write of mitigations requires the capabilities of the attack pattern taxonomy in the tenants of
 * the request: {@code MANAGE_TENANT_SETTINGS} to create, upsert and update, {@code
 * DELETE_TENANT_SETTINGS} to delete. Both URL forms map to the same handlers and are both tested.
 *
 * <p>The caller is a member of the default tenant only, so the route without a tenant in its path
 * resolves that same tenant. Rows are read back through the repository, after a flush and a clear,
 * in the scope of the default tenant that owns them.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Mitigation writes require the tenant settings capabilities")
class MitigationApiTest extends IntegrationTest {

  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final String NEW_NAME = "mitigation-written-by-the-request";

  enum Write {
    CREATE,
    UPSERT,
    UPDATE,
    DELETE
  }

  enum UrlForm {
    PLAIN(MITIGATION_URI),
    TENANT_IN_PATH(TENANT_MITIGATION_URI.replace("{" + TENANT_ID_PATH_VARIABLE + "}", TENANT));

    private final String base;

    UrlForm(String base) {
      this.base = base;
    }
  }

  /** What the member holds besides the membership of the tenant. */
  enum Holding {
    NOTHING(Set.of()),
    MANAGE_ONLY(Set.of(Capability.MANAGE_TENANT_SETTINGS)),
    WRITE_CAPABILITIES(
        Set.of(Capability.MANAGE_TENANT_SETTINGS, Capability.DELETE_TENANT_SETTINGS));

    private final Set<Capability> inTenant;

    Holding(Set<Capability> inTenant) {
      this.inTenant = inTenant;
    }
  }

  /** The seeded row's name, its id found by its external id, and whether a create landed. */
  record Stored(String seededName, String seededIdByExternalId, boolean created) {}

  @Autowired private MockMvc mvc;
  @Autowired private MitigationRepository mitigationRepository;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  private String seededId;
  private String seededName;
  private String seededExternalId;
  private String createdExternalId;

  @BeforeEach
  void seedMitigation() {
    CollectorMitigation mitigation = new CollectorMitigation();
    copyContent(createDefaultMitigationInput(), mitigation);
    mitigation.setTenant(new Tenant(TENANT));
    rowTenantScope.write(TENANT, () -> mitigationRepository.save(mitigation));
    seededId = mitigation.getId();
    seededName = mitigation.getName();
    seededExternalId = mitigation.getExternalId();
    createdExternalId = "M-" + UUID.randomUUID();
  }

  static Stream<Arguments> everyWrite() {
    return Stream.of(Write.values())
        .flatMap(write -> Stream.of(UrlForm.values()).map(form -> Arguments.of(write, form)));
  }

  @Nested
  @DisplayName("A member of the tenant")
  class Member {

    static Stream<Arguments> refusedWrites() {
      return Stream.of(UrlForm.values())
          .flatMap(
              form ->
                  Stream.of(
                      Arguments.of(Write.CREATE, form, Holding.NOTHING),
                      Arguments.of(Write.UPSERT, form, Holding.NOTHING),
                      Arguments.of(Write.UPDATE, form, Holding.NOTHING),
                      Arguments.of(Write.DELETE, form, Holding.NOTHING),
                      Arguments.of(Write.DELETE, form, Holding.MANAGE_ONLY)));
    }

    @ParameterizedTest(name = "{0} on the {1} URL holding {2}")
    @MethodSource("refusedWrites")
    @WithMockUser
    @DisplayName("Given a member without the capability, should refuse and leave the mitigations")
    void given_memberWithoutWriteCapability_should_refuseAndLeaveTheMitigations(
        Write write, UrlForm form, Holding holding) throws Exception {
      // Arrange
      grantToCaller(holding);
      Stored before = readStored();
      assertThat(before).isEqualTo(new Stored(seededName, seededId, false));

      // Act
      int status = perform(write, form);

      // Assert
      Stored after = readStored();
      assertSoftly(
          softly -> {
            softly.assertThat(status).as("status").isEqualTo(403);
            softly.assertThat(after).as("stored mitigations").isEqualTo(before);
          });
    }

    @ParameterizedTest(name = "{0} on the {1} URL")
    @MethodSource("io.openaev.api.mitigation.MitigationApiTest#everyWrite")
    @WithMockUser
    @DisplayName("Given a member with the capability, should apply the write")
    void given_memberWithWriteCapability_should_applyTheWrite(Write write, UrlForm form)
        throws Exception {
      // Arrange
      grantToCaller(Holding.WRITE_CAPABILITIES);

      // Act
      int status = perform(write, form);

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(readStored()).isEqualTo(getExpectedStored(write));
    }
  }

  @Nested
  @DisplayName("An administrator")
  class Administrator {

    @ParameterizedTest(name = "{0} on the {1} URL")
    @MethodSource("io.openaev.api.mitigation.MitigationApiTest#everyWrite")
    @WithMockUser(isAdmin = true)
    @DisplayName("Given an administrator, should apply the write")
    void given_administrator_should_applyTheWrite(Write write, UrlForm form) throws Exception {
      // Arrange
      grantToCaller(Holding.NOTHING);

      // Act
      int status = perform(write, form);

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(readStored()).isEqualTo(getExpectedStored(write));
    }
  }

  private void grantToCaller(Holding holding) {
    tenantHelper.grantCapabilitiesInTenant(TENANT, holding.inTenant);
  }

  private int perform(Write write, UrlForm form) throws Exception {
    return mvc.perform(buildRequest(write, form.base).with(csrf()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private MockHttpServletRequestBuilder buildRequest(Write write, String base) {
    return switch (write) {
      case CREATE -> attachJsonBody(post(base), createMitigationInput(NEW_NAME, createdExternalId));
      case UPSERT -> {
        MitigationUpsertInput input =
            new MitigationUpsertInput(List.of(createMitigationInput(NEW_NAME, seededExternalId)));
        yield attachJsonBody(post(base + "/upsert"), input);
      }
      case UPDATE ->
          attachJsonBody(
              put(base + "/{mitigationId}", seededId),
              createMitigationUpdateInput(NEW_NAME, seededExternalId));
      case DELETE -> delete(base + "/{mitigationId}", seededId);
    };
  }

  private static MockHttpServletRequestBuilder attachJsonBody(
      MockHttpServletRequestBuilder request, Object body) {
    return request.contentType(MediaType.APPLICATION_JSON).content(asJsonString(body));
  }

  private Stored getExpectedStored(Write write) {
    return switch (write) {
      case CREATE -> new Stored(seededName, seededId, true);
      case UPSERT, UPDATE -> new Stored(NEW_NAME, seededId, false);
      case DELETE -> new Stored(null, null, false);
    };
  }

  private Stored readStored() {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(
        TxCtx.forTenant(TENANT),
        () ->
            new Stored(
                mitigationRepository
                    .findCollectorMitigation(seededId)
                    .map(CollectorMitigation::getName)
                    .orElse(null),
                mitigationRepository
                    .findCollectorMitigationByExternalId(TENANT, seededExternalId)
                    .map(CollectorMitigation::getId)
                    .orElse(null),
                mitigationRepository
                    .findCollectorMitigationByExternalId(TENANT, createdExternalId)
                    .isPresent()));
  }
}
