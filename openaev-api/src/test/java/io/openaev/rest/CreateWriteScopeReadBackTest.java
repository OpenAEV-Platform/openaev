package io.openaev.rest;

import static io.openaev.api.credentials.CredentialApi.TENANT_CREDENTIALS_URI;
import static io.openaev.api.marking_definition.MarkingDefinitionApi.TENANT_MARKING_DEFINITIONS_URI;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.rest.challenge.ChallengeApi.CHALLENGE_URI;
import static io.openaev.rest.challenge.ChallengeApi.TENANT_CHALLENGE_URI;
import static io.openaev.rest.mapper.MapperApi.MAPPER_URI;
import static io.openaev.rest.mapper.MapperApi.TENANT_MAPPER_URI;
import static io.openaev.rest.payload.PayloadApi.PAYLOAD_URI;
import static io.openaev.rest.payload.PayloadApi.TENANT_PAYLOAD_URI;
import static io.openaev.rest.team.TeamApi.TEAM_URI;
import static io.openaev.rest.team.TeamApi.TENANT_TEAM_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.ImportMapper;
import io.openaev.database.model.Payload;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ImportMapperRepository;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.PayloadFixture;
import io.openaev.utils.fixtures.import_mapper.ImportMapperFixture;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads back the tenant of the row written by nine create handlers, on the prefixed route and with
 * {@code X-Tenant-Ids}, and checks that a caller of two tenants that names none gets a 400 and
 * writes nothing. A marking definition and a credential have a prefixed route only, so the header
 * and the no-selector cases do not apply to them. The two duplicates copy a source row of the
 * tenant the caller names.
 *
 * <p>The tenant is read with {@link JdbcTemplate}: the statement inspector rewrites a query of the
 * entity manager, and a read through it would pass whatever the handler wrote.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@TestPropertySource(properties = "openaev.enabled-dev-features=CREDENTIAL_ASSET")
@DisplayName("Create handlers write the row in the tenant of the request write scope")
class CreateWriteScopeReadBackTest extends IntegrationTest {

  private static final String DEFAULT_TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ImportMapperRepository importMapperRepository;
  @Autowired private PayloadRepository payloadRepository;

  private final List<String> committedTenantIds = new ArrayList<>();

  /** A create that has both routes: the body carries a marker the read-back finds the row by. */
  enum Create {
    TEAM(TEAM_URI, TENANT_TEAM_URI, "teams", "team_name") {
      @Override
      String body(String marker) {
        return "{\"team_name\":\"" + marker + "\"}";
      }
    },
    CHALLENGE(CHALLENGE_URI, TENANT_CHALLENGE_URI, "challenges", "challenge_name") {
      @Override
      String body(String marker) {
        return "{\"challenge_name\":\""
            + marker
            + "\",\"challenge_category\":\"c\",\"challenge_content\":\"x\",\"challenge_score\":1.0,"
            + "\"challenge_max_attempts\":1,"
            + "\"challenge_flags\":[{\"flag_type\":\"VALUE\",\"flag_value\":\"v\"}]}";
      }
    },
    ASSET_GROUP(
        "/api/asset_groups", TENANT_PREFIX + "/asset_groups", "asset_groups", "asset_group_name") {
      @Override
      String body(String marker) {
        return "{\"asset_group_name\":\"" + marker + "\"}";
      }
    },
    AI_TARGET("/api/ai_targets", TENANT_PREFIX + "/ai_targets", "assets", "asset_name") {
      @Override
      String body(String marker) {
        return "{\"asset_name\":\""
            + marker
            + "\",\"ai_target_provider\":\"OPENAI_COMPATIBLE\",\"ai_target_modality\":\"TEXT\"}";
      }
    },
    SECURITY_PLATFORM(
        "/api/security_platforms", TENANT_PREFIX + "/security_platforms", "assets", "asset_name") {
      @Override
      String body(String marker) {
        return "{\"asset_name\":\"" + marker + "\",\"security_platform_type\":\"SIEM\"}";
      }
    };

    final String uri;
    final String tenantUri;
    final String table;
    final String markerColumn;

    Create(String uri, String tenantUri, String table, String markerColumn) {
      this.uri = uri;
      this.tenantUri = tenantUri;
      this.table = table;
      this.markerColumn = markerColumn;
    }

    abstract String body(String marker);
  }

  /** A create that exists on the prefixed route only. */
  enum PrefixedOnlyCreate {
    MARKING_DEFINITION(
        TENANT_MARKING_DEFINITIONS_URI, "marking_definitions", "marking_definition_definition") {
      @Override
      RequestBuilder request(String uri, String tenantId, String marker) {
        return post(uri, tenantId)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"marking_definition_type\":\"statement\",\"marking_definition_definition\":\""
                    + marker
                    + "\",\"marking_definition_color\":\"#123456\",\"marking_definition_order\":1}")
            .with(csrf());
      }
    },
    CREDENTIAL(TENANT_CREDENTIALS_URI, "secret_references", "secret_reference_name") {
      @Override
      RequestBuilder request(String uri, String tenantId, String marker) {
        String input =
            "{\"credential_name\":\""
                + marker
                + "\",\"credential_type\":\"IDENTITY\","
                + "\"credential_auth_method\":\"USERNAME_PASSWORD\","
                + "\"credential_username\":\"user\",\"credential_password\":\"password\"}";
        return multipart(uri, tenantId)
            .file(
                new MockMultipartFile(
                    "input",
                    "",
                    MediaType.APPLICATION_JSON_VALUE,
                    input.getBytes(StandardCharsets.UTF_8)))
            .with(csrf());
      }
    };

    final String tenantUri;
    final String table;
    final String markerColumn;

    PrefixedOnlyCreate(String tenantUri, String table, String markerColumn) {
      this.tenantUri = tenantUri;
      this.table = table;
      this.markerColumn = markerColumn;
    }

    abstract RequestBuilder request(String uri, String tenantId, String marker);
  }

  /** A duplicate of a row of tenant B: the copy takes the write tenant, which is tenant B. */
  enum Duplicate {
    MAPPER(MAPPER_URI + "/{id}", TENANT_MAPPER_URI + "/{id}", "import_mappers", "mapper_id"),
    PAYLOAD(
        PAYLOAD_URI + "/{id}/duplicate",
        TENANT_PAYLOAD_URI + "/{id}/duplicate",
        "payloads",
        "payload_id");

    final String uri;
    final String tenantUri;
    final String table;
    final String idColumn;

    Duplicate(String uri, String tenantUri, String table, String idColumn) {
      this.uri = uri;
      this.tenantUri = tenantUri;
      this.table = table;
      this.idColumn = idColumn;
    }
  }

  @Nested
  @DisplayName("Creates with a prefixed route and a non-prefixed route")
  class BothRoutes {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Create.class)
    @DisplayName("On the prefixed route, the row is written in the tenant of the path")
    void given_prefixedRoute_should_writeInPathTenant(Create create) throws Exception {
      // Arrange
      String tenantB = joinDefaultAndOtherTenant();
      String marker = marker();

      // Act
      mvc.perform(
              post(create.tenantUri, tenantB)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(create.body(marker))
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      assertThat(tenantsOf(create.table, create.markerColumn, marker)).containsExactly(tenantB);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Create.class)
    @DisplayName("With X-Tenant-Ids naming one tenant, the row is written in that tenant")
    void given_headerNamingOneTenant_should_writeInThatTenant(Create create) throws Exception {
      // Arrange
      String tenantB = joinDefaultAndOtherTenant();
      String marker = marker();

      // Act
      mvc.perform(
              post(create.uri)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(create.body(marker))
                  .header(TENANT_IDS_HEADER, tenantB)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      assertThat(tenantsOf(create.table, create.markerColumn, marker)).containsExactly(tenantB);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Create.class)
    @DisplayName(
        "For a caller of two tenants with no header, the create is refused and writes nothing")
    void given_callerOfTwoTenantsAndNoHeader_should_refuseAndWriteNothing(Create create)
        throws Exception {
      // Arrange
      joinDefaultAndOtherTenant();
      String marker = marker();

      // Act
      mvc.perform(
              post(create.uri)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(create.body(marker))
                  .with(csrf()))
          // Assert
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertThat(tenantsOf(create.table, create.markerColumn, marker)).isEmpty();
    }
  }

  @Nested
  @DisplayName("Creates with a prefixed route only")
  class PrefixedOnly {

    @ParameterizedTest(name = "{0}")
    @EnumSource(PrefixedOnlyCreate.class)
    @DisplayName("On the prefixed route, the row is written in the tenant of the path")
    void given_prefixedRoute_should_writeInPathTenant(PrefixedOnlyCreate create) throws Exception {
      // Arrange: committed, because the secret of a credential is written in its own transaction
      String tenantB = committedTenantWithCurrentUser();
      String marker = marker();

      // Act
      mvc.perform(create.request(create.tenantUri, tenantB, marker))
          .andExpect(status().is2xxSuccessful());

      // Assert
      assertThat(tenantsOf(create.table, create.markerColumn, marker)).containsExactly(tenantB);
    }
  }

  @Nested
  @DisplayName("Duplicates of a row of another tenant")
  class Duplicates {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Duplicate.class)
    @DisplayName("On the prefixed route, the copy is written in the tenant of the path")
    void given_prefixedRoute_should_writeTheCopyInPathTenant(Duplicate duplicate) throws Exception {
      // Arrange
      String tenantB = joinDefaultAndOtherTenant();
      String sourceId = sourceIn(duplicate, tenantB);
      long before = rowCount(duplicate.table);

      // Act
      String copyId = duplicatedId(post(duplicate.tenantUri, tenantB, sourceId), duplicate);

      // Assert
      assertThat(rowCount(duplicate.table)).isEqualTo(before + 1);
      assertThat(tenantsOf(duplicate.table, duplicate.idColumn, copyId)).containsExactly(tenantB);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Duplicate.class)
    @DisplayName("With X-Tenant-Ids naming one tenant, the copy is written in that tenant")
    void given_headerNamingOneTenant_should_writeTheCopyInThatTenant(Duplicate duplicate)
        throws Exception {
      // Arrange
      String tenantB = joinDefaultAndOtherTenant();
      String sourceId = sourceIn(duplicate, tenantB);
      long before = rowCount(duplicate.table);

      // Act
      String copyId =
          duplicatedId(post(duplicate.uri, sourceId).header(TENANT_IDS_HEADER, tenantB), duplicate);

      // Assert
      assertThat(rowCount(duplicate.table)).isEqualTo(before + 1);
      assertThat(tenantsOf(duplicate.table, duplicate.idColumn, copyId)).containsExactly(tenantB);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Duplicate.class)
    @DisplayName(
        "For a caller of two tenants with no header, the duplicate is refused and writes nothing")
    void given_callerOfTwoTenantsAndNoHeader_should_refuseAndWriteNothing(Duplicate duplicate)
        throws Exception {
      // Arrange
      String tenantB = joinDefaultAndOtherTenant();
      String sourceId = sourceIn(duplicate, tenantB);
      long before = rowCount(duplicate.table);

      // Act
      mvc.perform(
              post(duplicate.uri, sourceId).contentType(MediaType.APPLICATION_JSON).with(csrf()))
          // Assert
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("TENANT_WRITE_SCOPE"));
      assertThat(rowCount(duplicate.table)).isEqualTo(before);
    }
  }

  private String sourceIn(Duplicate duplicate, String tenantId) {
    String sourceId;
    switch (duplicate) {
      case MAPPER -> {
        ImportMapper mapper = ImportMapperFixture.createDefaultImportMapper();
        mapper.setTenant(new Tenant(tenantId));
        sourceId = importMapperRepository.save(mapper).getId();
      }
      case PAYLOAD -> {
        Payload payload = PayloadFixture.createDefaultCommand();
        payload.setTenant(new Tenant(tenantId));
        sourceId = payloadRepository.save(payload).getId();
      }
      default -> throw new IllegalArgumentException(duplicate.name());
    }
    // Written here, not inside the request: the fixture rows belong to the test.
    entityManager.flush();
    return sourceId;
  }

  private String duplicatedId(MockHttpServletRequestBuilder request, Duplicate duplicate)
      throws Exception {
    String response =
        mvc.perform(request.contentType(MediaType.APPLICATION_JSON).with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(
        response, "$." + (duplicate == Duplicate.MAPPER ? "import_mapper_id" : "payload_id"));
  }

  @AfterEach
  void cleanupCommittedTenants() {
    if (committedTenantIds.isEmpty()) {
      return;
    }
    tenantHelper.deleteCommittedTenants(committedTenantIds.toArray(String[]::new));
    committedTenantIds.clear();
  }

  private String committedTenantWithCurrentUser() throws Exception {
    Tenant tenant = tenantHelper.createTenantWithCurrentUser("create-read-back-c-" + marker());
    committedTenantIds.add(tenant.getId());
    entityManager.flush();
    entityManager.clear();
    TestTransaction.flagForCommit();
    TestTransaction.end();
    TestTransaction.start();
    return tenant.getId();
  }

  private String joinDefaultAndOtherTenant() throws Exception {
    String tenantB =
        tenantHelper.createTenantWithCurrentUser("create-read-back-b-" + marker()).getId();
    tenantHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
    return tenantB;
  }

  private static String marker() {
    return "rb-" + UUID.randomUUID().toString().substring(0, 8);
  }

  // Through JdbcTemplate on purpose: a native query on the entity manager goes through the
  // statement inspector, which reads only the rows of the request scope.
  private List<String> tenantsOf(String table, String column, String value) {
    entityManager.flush();
    return jdbcTemplate.queryForList(
        "SELECT tenant_id FROM " + table + " WHERE lower(CAST(" + column + " AS text)) = lower(?)",
        String.class,
        value);
  }

  private long rowCount(String table) {
    entityManager.flush();
    Long count = jdbcTemplate.queryForObject("SELECT count(*) FROM " + table, Long.class);
    return count == null ? 0L : count;
  }
}
