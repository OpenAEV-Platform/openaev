package io.openaev.api.marking_definition;

import static io.openaev.service.marking_definition.MarkingDefinitionService.DUPLICATE_ORDER_MESSAGE;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createDefaultMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.opencsv.CSVReaderBuilder;
import io.openaev.IntegrationTest;
import io.openaev.api.marking_definition.form.MarkingDefinitionInput;
import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Group;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.MarkingDefinitionRepository;
import io.openaev.rest.exception.MarkingAboveClearanceException;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.MarkingDefinitionFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.openaev.utils.pagination.SortField;
import jakarta.persistence.EntityManager;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@DisplayName("Marking definition API")
class MarkingDefinitionApiTest extends IntegrationTest {

  private static final String URI = "/api/tenants/{tenantId}/marking_definitions";

  @Autowired private MockMvc mvc;
  @Autowired private MarkingDefinitionRepository repository;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantIsolationTestHelper tenantIsolationTestHelper;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private MarkingClearanceCacheManager markingClearanceCacheManager;

  @Nested
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_MARKING_DEFINITION,
        Capability.DELETE_MARKING_DEFINITION,
        Capability.ACCESS_MARKING_DEFINITION
      },
      // These tests target Tenant.DEFAULT_TENANT_UUID directly (no tenant of their own), so the
      // mock user needs real membership there for TenantInterceptor to let the request through.
      autoJoinDefaultTenant = true)
  @DisplayName("CRUD operations")
  class CrudOperations {

    @Test
    @DisplayName("given_validInput_should_createMarkingDefinition")
    void given_validInput_should_createMarkingDefinition() throws Exception {
      // Arrange
      String body =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "TLP:BLUE",
            "marking_definition_color": "#2196F3",
            "marking_definition_order": 6
          }
          """;
      // Creating is bounded by the caller's own clearance on the type.
      grantToCaller(
          createPersistedMarkingDefinition(
              Tenant.DEFAULT_TENANT_UUID,
              "TLP",
              "TLP:CLEARANCE-CEILING",
              "#000000",
              100,
              Instant.now()));

      // Act & Assert
      mvc.perform(
              post(URI, Tenant.DEFAULT_TENANT_UUID)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body)
                  .with(csrf()))
          .andExpect(status().isCreated())
          .andExpect(jsonPath("$.marking_definition_type").value("TLP"))
          .andExpect(jsonPath("$.marking_definition_definition").value("TLP:BLUE"))
          .andExpect(jsonPath("$.marking_definition_color").value("#2196F3"))
          .andExpect(jsonPath("$.marking_definition_order").value(6))
          .andExpect(jsonPath("$.marking_definition_protected").value(false));
    }

    @Test
    @DisplayName("given_negativeOrder_should_rejectCreation")
    void given_negativeOrder_should_rejectCreation() throws Exception {
      // Arrange
      String body =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "TLP:INVALID",
            "marking_definition_color": "#2196F3",
            "marking_definition_order": -1
          }
          """;

      // Act & Assert
      mvc.perform(
              post(URI, Tenant.DEFAULT_TENANT_UUID)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("given_blankColor_should_rejectCreation")
    void given_blankColor_should_rejectCreation() throws Exception {
      // Arrange
      long countBefore = repository.count();
      String body =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "TLP:BLANK-COLOR",
            "marking_definition_color": "",
            "marking_definition_order": 7
          }
          """;

      // Act & Assert
      mvc.perform(
              post(URI, Tenant.DEFAULT_TENANT_UUID)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());

      assertThat(repository.count()).isEqualTo(countBefore);
    }

    @Test
    @DisplayName("given_whitespaceColor_should_rejectCreation")
    void given_whitespaceColor_should_rejectCreation() throws Exception {
      // Arrange
      long countBefore = repository.count();
      String body =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "TLP:WHITESPACE-COLOR",
            "marking_definition_color": "   ",
            "marking_definition_order": 7
          }
          """;

      // Act & Assert
      mvc.perform(
              post(URI, Tenant.DEFAULT_TENANT_UUID)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());

      assertThat(repository.count()).isEqualTo(countBefore);
    }

    @Test
    @DisplayName("given_missingColor_should_rejectCreation")
    void given_missingColor_should_rejectCreation() throws Exception {
      // Arrange
      long countBefore = repository.count();
      String body =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "TLP:MISSING-COLOR",
            "marking_definition_order": 8
          }
          """;

      // Act & Assert
      mvc.perform(
              post(URI, Tenant.DEFAULT_TENANT_UUID)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());

      assertThat(repository.count()).isEqualTo(countBefore);
    }

    @Test
    @DisplayName("given_malformedColor_should_rejectCreation")
    void given_malformedColor_should_rejectCreation() throws Exception {
      // Arrange
      String body =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "TLP:MALFORMED-COLOR",
            "marking_definition_color": "not-a-hex-color",
            "marking_definition_order": 7
          }
          """;

      // Act & Assert
      mvc.perform(
              post(URI, Tenant.DEFAULT_TENANT_UUID)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("given_blankColor_should_rejectUpdate")
    void given_blankColor_should_rejectUpdate() throws Exception {
      // Arrange
      MarkingDefinition existing =
          createPersistedMarkingDefinition(
              Tenant.DEFAULT_TENANT_UUID,
              "TLP",
              "TLP:UPDATE-BLANK-COLOR",
              "#123456",
              5,
              Instant.parse("2026-01-02T10:00:00Z"));
      String body =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "TLP:UPDATE-BLANK-COLOR",
            "marking_definition_color": "",
            "marking_definition_order": 5
          }
          """;

      // Act
      mvc.perform(
              put(URI + "/{id}", Tenant.DEFAULT_TENANT_UUID, existing.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());

      // Assert
      MarkingDefinition reloaded = repository.findById(existing.getId()).orElseThrow();
      assertThat(reloaded.getColor()).isEqualTo("#123456");
    }

    @Test
    @DisplayName("given_whitespaceColor_should_rejectUpdate")
    void given_whitespaceColor_should_rejectUpdate() throws Exception {
      // Arrange
      MarkingDefinition existing =
          createPersistedMarkingDefinition(
              Tenant.DEFAULT_TENANT_UUID,
              "TLP",
              "TLP:UPDATE-WHITESPACE-COLOR",
              "#654321",
              6,
              Instant.parse("2026-01-03T10:00:00Z"));
      String body =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "TLP:UPDATE-WHITESPACE-COLOR",
            "marking_definition_color": "   ",
            "marking_definition_order": 6
          }
          """;

      // Act
      mvc.perform(
              put(URI + "/{id}", Tenant.DEFAULT_TENANT_UUID, existing.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());

      // Assert
      MarkingDefinition reloaded = repository.findById(existing.getId()).orElseThrow();
      assertThat(reloaded.getColor()).isEqualTo("#654321");
    }

    @Test
    @DisplayName("given_protectedDefinition_should_notDelete")
    void given_protectedDefinition_should_notDelete() throws Exception {
      // Arrange
      MarkingDefinition protectedDefinition =
          MarkingDefinitionFixture.createProtectedMarkingDefinition("TLP", "TLP:RED", 5, "#E53935");
      protectedDefinition.setTenant(
          entityManager.getReference(Tenant.class, Tenant.DEFAULT_TENANT_UUID));
      MarkingDefinition saved = repository.save(protectedDefinition);
      // Cleared for it, so the refusal can only come from the protection.
      grantToCaller(saved);

      // Act & Assert
      mvc.perform(delete(URI + "/{id}", Tenant.DEFAULT_TENANT_UUID, saved.getId()).with(csrf()))
          .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("given_definitionGrantedToCallersGroup_should_deleteAndRevokeGrant")
    void given_definitionGrantedToCallersGroup_should_deleteAndRevokeGrant() throws Exception {
      // Arrange - the caller's group holds the definition, so the group sits in the session
      // through the caller when the delete is flushed.
      MarkingDefinition granted =
          createPersistedMarkingDefinition(
              Tenant.DEFAULT_TENANT_UUID, "TLP", uniqueDefinition(), "#00AA00", 61, Instant.now());
      Group group = TenantGroupFixture.getGroup("marking-delete-" + uniqueDefinition());
      group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
      group.getMarkings().add(granted);
      tenantGroupComposer.forGroup(group).persist();
      entityManager.flush();

      // Act
      mvc.perform(delete(URI + "/{id}", Tenant.DEFAULT_TENANT_UUID, granted.getId()).with(csrf()))
          .andExpect(status().isNoContent());
      // The test transaction never commits: flush to run what the commit would.
      entityManager.flush();
      entityManager.clear();

      // Assert
      assertThat(repository.findById(granted.getId())).isEmpty();
      assertThat(entityManager.find(Group.class, group.getId()).getMarkings()).isEmpty();
    }
  }

  @Nested
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_MARKING_DEFINITION,
        Capability.ACCESS_MARKING_DEFINITION
      })
  @DisplayName("Tenant isolation")
  class TenantIsolation {

    @Test
    @DisplayName("given_twoTenantRows_should_onlyListTenantARowUnderTenantAPath")
    void given_twoTenantRows_should_onlyListTenantARowUnderTenantAPath() throws Exception {
      // Arrange
      Tenant tenantA =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-tenant-a",
              Set.of(Capability.MANAGE_MARKING_DEFINITION, Capability.ACCESS_MARKING_DEFINITION));
      Tenant tenantB =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-tenant-b",
              Set.of(Capability.MANAGE_MARKING_DEFINITION, Capability.ACCESS_MARKING_DEFINITION));

      MarkingDefinition tenantARow =
          createPersistedMarkingDefinition(
              tenantA.getId(),
              "TLP",
              "TENANT-A-ONLY",
              "#0066CC",
              10,
              Instant.parse("2026-01-01T10:00:00Z"));
      MarkingDefinition tenantBRow =
          createPersistedMarkingDefinition(
              tenantB.getId(),
              "TLP",
              "TENANT-B-ONLY",
              "#CC6600",
              20,
              Instant.parse("2026-01-01T11:00:00Z"));

      // Cleared for both, so only the tenant scope can exclude the other tenant's row.
      grantToCaller(tenantARow, tenantBRow);
      SearchPaginationInput input = new SearchPaginationInput();

      // Act
      // A single test method stays on one tenant path: TenantScopeTransactionAspect refuses to
      // redefine the tenant scope already set on this transaction.
      String responseA =
          mvc.perform(
                  post(URI + "/search", tenantA.getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> idsA = JsonPath.read(responseA, "$.content[*].marking_definition_id");
      assertThat(idsA).contains(tenantARow.getId()).doesNotContain(tenantBRow.getId());
    }

    @Test
    @DisplayName("given_twoTenantRows_should_onlyListTenantBRowUnderTenantBPath")
    void given_twoTenantRows_should_onlyListTenantBRowUnderTenantBPath() throws Exception {
      // Arrange
      Tenant tenantA =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-tenant-a",
              Set.of(Capability.MANAGE_MARKING_DEFINITION, Capability.ACCESS_MARKING_DEFINITION));
      Tenant tenantB =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-tenant-b",
              Set.of(Capability.MANAGE_MARKING_DEFINITION, Capability.ACCESS_MARKING_DEFINITION));

      MarkingDefinition tenantARow =
          createPersistedMarkingDefinition(
              tenantA.getId(),
              "TLP",
              "TENANT-A-ONLY",
              "#0066CC",
              10,
              Instant.parse("2026-01-01T10:00:00Z"));
      MarkingDefinition tenantBRow =
          createPersistedMarkingDefinition(
              tenantB.getId(),
              "TLP",
              "TENANT-B-ONLY",
              "#CC6600",
              20,
              Instant.parse("2026-01-01T11:00:00Z"));

      // Cleared for both, so only the tenant scope can exclude the other tenant's row.
      grantToCaller(tenantARow, tenantBRow);
      SearchPaginationInput input = new SearchPaginationInput();

      // Act
      // A single test method stays on one tenant path: TenantScopeTransactionAspect refuses to
      // redefine the tenant scope already set on this transaction.
      String responseB =
          mvc.perform(
                  post(URI + "/search", tenantB.getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> idsB = JsonPath.read(responseB, "$.content[*].marking_definition_id");
      assertThat(idsB).contains(tenantBRow.getId()).doesNotContain(tenantARow.getId());
    }

    @Test
    @DisplayName("given_crossTenantUpdate_should_notUpdateRow")
    void given_crossTenantUpdate_should_notUpdateRow() throws Exception {
      // Arrange
      Tenant tenantA =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-update-a",
              Set.of(Capability.MANAGE_MARKING_DEFINITION, Capability.ACCESS_MARKING_DEFINITION));
      Tenant tenantB =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-update-b",
              Set.of(Capability.MANAGE_MARKING_DEFINITION, Capability.ACCESS_MARKING_DEFINITION));

      MarkingDefinition tenantARow =
          createPersistedMarkingDefinition(
              tenantA.getId(),
              "TLP",
              "ORIGINAL-A",
              "#123456",
              3,
              Instant.parse("2026-02-01T10:00:00Z"));

      String updateBody =
          """
          {
            "marking_definition_type": "TLP",
            "marking_definition_definition": "MUTATED-B",
            "marking_definition_color": "#FFFFFF",
            "marking_definition_order": 99
          }
          """;

      // Act
      mvc.perform(
              put(URI + "/{id}", tenantB.getId(), tenantARow.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(updateBody)
                  .with(csrf()))
          .andExpect(status().is4xxClientError());

      // Assert
      MarkingDefinition reloaded = repository.findById(tenantARow.getId()).orElseThrow();
      assertThat(reloaded.getDefinition()).isEqualTo("ORIGINAL-A");
      assertThat(reloaded.getColor()).isEqualTo("#123456");
      assertThat(reloaded.getOrder()).isEqualTo(3);
    }
  }

  @Nested
  @WithMockUser(withCapabilities = Capability.ACCESS_MARKING_DEFINITION)
  @DisplayName("Assigned check")
  class AssignedCheck {

    @BeforeEach
    void setUp() {
      markingDefinitionComposer.reset();
      endpointComposer.reset();
      tenantGroupComposer.reset();
    }

    @Test
    @WithMockUser(
        withCapabilities = Capability.ACCESS_MARKING_DEFINITION,
        autoJoinDefaultTenant = true)
    @DisplayName("given_markingCarriedByAnAsset_should_returnTrue")
    void given_markingCarriedByAnAsset_should_returnTrue() throws Exception {
      // Arrange
      MarkingDefinition marking = persistedMarking(Tenant.DEFAULT_TENANT_UUID);
      persistedAssetCarrying(marking);
      grantCeilingAbove(Tenant.DEFAULT_TENANT_UUID, marking);

      // Act & Assert
      mvc.perform(
              get(URI + "/{id}/assigned", Tenant.DEFAULT_TENANT_UUID, marking.getId())
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$").value(true));
    }

    @Test
    @WithMockUser(
        withCapabilities = Capability.ACCESS_MARKING_DEFINITION,
        autoJoinDefaultTenant = true)
    @DisplayName("given_markingGrantedOnlyToAGroup_should_returnTrue")
    void given_markingGrantedOnlyToAGroup_should_returnTrue() throws Exception {
      // Arrange - no entity carries the marking, so only groups_markings can make it assigned.
      MarkingDefinition marking = persistedMarking(Tenant.DEFAULT_TENANT_UUID);
      persistedGroupGranting(marking);
      grantCeilingAbove(Tenant.DEFAULT_TENANT_UUID, marking);

      // Act & Assert
      mvc.perform(
              get(URI + "/{id}/assigned", Tenant.DEFAULT_TENANT_UUID, marking.getId())
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$").value(true));
    }

    @Test
    @WithMockUser(
        withCapabilities = Capability.ACCESS_MARKING_DEFINITION,
        autoJoinDefaultTenant = true)
    @DisplayName("given_markingCarriedByNoEntity_should_returnFalse")
    void given_markingCarriedByNoEntity_should_returnFalse() throws Exception {
      // Arrange
      MarkingDefinition marking = persistedMarking(Tenant.DEFAULT_TENANT_UUID);
      grantCeilingAbove(Tenant.DEFAULT_TENANT_UUID, marking);
      entityManager.flush();

      // Act & Assert
      mvc.perform(
              get(URI + "/{id}/assigned", Tenant.DEFAULT_TENANT_UUID, marking.getId())
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$").value(false));
    }

    @Test
    @WithMockUser(
        withCapabilities = Capability.ACCESS_MARKING_DEFINITION,
        autoJoinDefaultTenant = true)
    @DisplayName("given_unknownId_should_returnNotFound")
    void given_unknownId_should_returnNotFound() throws Exception {
      // Arrange
      String unknownId = UUID.randomUUID().toString();

      // Act & Assert
      mvc.perform(
              get(URI + "/{id}/assigned", Tenant.DEFAULT_TENANT_UUID, unknownId)
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("given_markingOfAnotherTenant_should_notRevealAssignment")
    void given_markingOfAnotherTenant_should_notRevealAssignment() throws Exception {
      // Arrange
      Tenant tenantA =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-assigned-a", Set.of(Capability.ACCESS_MARKING_DEFINITION));
      Tenant tenantB =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-assigned-b", Set.of(Capability.ACCESS_MARKING_DEFINITION));
      MarkingDefinition tenantAMarking = persistedMarking(tenantA.getId());
      persistedAssetCarrying(tenantAMarking);

      // Act & Assert - the tenant B caller must not learn whether tenant A's definition is in use.
      mvc.perform(
              get(URI + "/{id}/assigned", tenantB.getId(), tenantAMarking.getId())
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(
        withCapabilities = Capability.ACCESS_MARKING_DEFINITION,
        autoJoinDefaultTenant = true)
    @DisplayName("given_markingAboveOwnClearance_should_notRevealAssignment")
    void given_markingAboveOwnClearance_should_notRevealAssignment() throws Exception {
      // Arrange - search does not reveal it, so whether it is in use must not leak either.
      MarkingDefinition marking = persistedMarking(Tenant.DEFAULT_TENANT_UUID);
      persistedAssetCarrying(marking);

      // Act & Assert
      mvc.perform(
              get(URI + "/{id}/assigned", Tenant.DEFAULT_TENANT_UUID, marking.getId())
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(autoJoinDefaultTenant = true)
    @DisplayName("given_missingAccessCapability_should_returnForbidden")
    void given_missingAccessCapability_should_returnForbidden() throws Exception {
      // Arrange - tenant membership is granted, so the 403 can only come from @AccessControl.
      MarkingDefinition marking = persistedMarking(Tenant.DEFAULT_TENANT_UUID);
      persistedAssetCarrying(marking);

      // Act & Assert
      mvc.perform(
              get(URI + "/{id}/assigned", Tenant.DEFAULT_TENANT_UUID, marking.getId())
                  .accept(MediaType.APPLICATION_JSON))
          .andExpect(status().isForbidden());
    }

    private MarkingDefinition persistedMarking(String tenantId) {
      return markingDefinitionComposer
          .forMarkingDefinition(createDefaultMarkingDefinition())
          .withTenantId(tenantId)
          .persist()
          .get();
    }

    private void persistedAssetCarrying(MarkingDefinition marking) {
      Endpoint endpoint = EndpointFixture.createEndpoint("marking-assigned-" + uniqueDefinition());
      endpoint.setMarkingIds(new String[] {marking.getId()});
      endpointComposer.forEndpoint(endpoint).persist();
      entityManager.flush();
    }

    private void persistedGroupGranting(MarkingDefinition marking) {
      Group group = TenantGroupFixture.getGroup("marking-assigned-" + uniqueDefinition());
      group.getMarkings().add(marking);
      tenantGroupComposer.forGroup(group).persist();
      entityManager.flush();
    }
  }

  @Nested
  @WithMockUser(withCapabilities = Capability.ACCESS_MARKING_DEFINITION)
  @DisplayName("Search, filter and sort")
  class SearchFilterSort {

    @Test
    @DisplayName("given_typeAndColorFilters_should_returnMatchingRowsOnly")
    void given_typeAndColorFilters_should_returnMatchingRowsOnly() throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-filter", Set.of(Capability.ACCESS_MARKING_DEFINITION));

      MarkingDefinition matching =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "MATCH", "#00AA00", 1, Instant.parse("2026-03-01T10:00:00Z"));
      MarkingDefinition wrongColor =
          createPersistedMarkingDefinition(
              tenant.getId(),
              "TLP",
              "WRONG-COLOR",
              "#AA0000",
              2,
              Instant.parse("2026-03-01T11:00:00Z"));
      MarkingDefinition wrongType =
          createPersistedMarkingDefinition(
              tenant.getId(),
              "PAP",
              "WRONG-TYPE",
              "#00AA00",
              3,
              Instant.parse("2026-03-01T12:00:00Z"));

      grantToCaller(matching, wrongColor, wrongType);
      SearchPaginationInput input = new SearchPaginationInput();
      input.setFilterGroup(
          Filters.FilterGroup.filterGroupWithFilters(
              List.of(
                  Filters.Filter.getNewDefaultEqualFilter(
                      "marking_definition_type", List.of("TLP")),
                  Filters.Filter.getNewDefaultEqualFilter(
                      "marking_definition_color", List.of("#00AA00")))));

      // Act
      String response =
          mvc.perform(
                  post(URI + "/search", tenant.getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].marking_definition_id");
      assertThat(ids).containsExactly(matching.getId());
      assertThat(ids).doesNotContain(wrongColor.getId(), wrongType.getId());
    }

    @ParameterizedTest(name = "search {0}")
    @ValueSource(strings = {"SEARCH-ME", "1a2b3c", "#1A2B3C"})
    @DisplayName("given_textInDefinitionOrColor_should_matchItsRowOnly")
    void given_textInDefinitionOrColor_should_matchItsRowOnly(String textSearch) throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-text-search", Set.of(Capability.ACCESS_MARKING_DEFINITION));

      MarkingDefinition matching =
          createPersistedMarkingDefinition(
              tenant.getId(),
              "TLP",
              "SEARCH-ME-DEFINITION",
              "#1A2B3C",
              4,
              Instant.parse("2026-04-01T09:00:00Z"));
      MarkingDefinition other =
          createPersistedMarkingDefinition(
              tenant.getId(),
              "TLP",
              "OTHER-DEFINITION",
              "#202020",
              5,
              Instant.parse("2026-04-01T10:00:00Z"));

      grantToCaller(matching, other);
      SearchPaginationInput input = new SearchPaginationInput();
      input.setTextSearch(textSearch);

      // Act
      String response =
          mvc.perform(
                  post(URI + "/search", tenant.getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].marking_definition_id");
      assertThat(ids).containsExactly(matching.getId()).doesNotContain(other.getId());
    }

    @Test
    @DisplayName("given_sortByOrderDesc_should_returnHighestOrderFirst")
    void given_sortByOrderDesc_should_returnHighestOrderFirst() throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-sort-order", Set.of(Capability.ACCESS_MARKING_DEFINITION));

      MarkingDefinition low =
          createPersistedMarkingDefinition(
              tenant.getId(),
              "TLP",
              "ORDER-LOW",
              "#111111",
              1,
              Instant.parse("2026-05-01T08:00:00Z"));
      MarkingDefinition high =
          createPersistedMarkingDefinition(
              tenant.getId(),
              "TLP",
              "ORDER-HIGH",
              "#222222",
              9,
              Instant.parse("2026-05-01T09:00:00Z"));

      grantToCaller(low, high);
      SearchPaginationInput input = new SearchPaginationInput();
      input.setSorts(
          List.of(
              SortField.builder().property("marking_definition_order").direction("desc").build()));

      // Act
      String response =
          mvc.perform(
                  post(URI + "/search", tenant.getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].marking_definition_id");
      assertThat(ids.indexOf(high.getId())).isLessThan(ids.indexOf(low.getId()));
    }

    @Test
    @DisplayName("given_sortByCreatedAtAsc_should_returnOldestFirst")
    void given_sortByCreatedAtAsc_should_returnOldestFirst() throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-sort-created-at", Set.of(Capability.ACCESS_MARKING_DEFINITION));

      MarkingDefinition oldest =
          createPersistedMarkingDefinition(
              tenant.getId(),
              "TLP",
              "CREATED-OLDEST",
              "#333333",
              2,
              Instant.parse("2026-06-01T08:00:00Z"));
      MarkingDefinition newest =
          createPersistedMarkingDefinition(
              tenant.getId(),
              "TLP",
              "CREATED-NEWEST",
              "#444444",
              3,
              Instant.parse("2026-06-01T10:00:00Z"));

      grantToCaller(oldest, newest);
      SearchPaginationInput input = new SearchPaginationInput();
      input.setSorts(
          List.of(
              SortField.builder()
                  .property("marking_definition_created_at")
                  .direction("asc")
                  .build()));

      // Act
      String response =
          mvc.perform(
                  post(URI + "/search", tenant.getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> ids = JsonPath.read(response, "$.content[*].marking_definition_id");
      assertThat(ids.indexOf(oldest.getId())).isLessThan(ids.indexOf(newest.getId()));
    }
  }

  @Nested
  @WithMockUser(withCapabilities = Capability.ACCESS_MARKING_DEFINITION)
  @DisplayName("GET /assignable")
  class Assignable {

    @Test
    @DisplayName("given_partialClearance_should_onlyReturnAssignableDefinitionsByOrder")
    void given_partialClearance_should_onlyReturnAssignableDefinitionsByOrder() throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-assignable-partial", Set.of(Capability.ACCESS_MARKING_DEFINITION));
      MarkingDefinition tlpMid =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "ASSIGNABLE-MID", "#AAAA00", 62, Instant.now());
      MarkingDefinition tlpLow =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "ASSIGNABLE-LOW", "#00AA00", 61, Instant.now());
      MarkingDefinition tlpHigh =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "NOT-ASSIGNABLE-HIGH", "#AA0000", 63, Instant.now());
      MarkingDefinition papOther =
          createPersistedMarkingDefinition(
              tenant.getId(), "PAP", "NOT-ASSIGNABLE-PAP", "#0000AA", 61, Instant.now());
      // Clearance is cumulative per type: holding the mid TLP also clears the lower one.
      grantToCaller(tlpMid);

      // Act
      List<String> ids = assignableIds(tenant.getId());

      // Assert
      assertThat(ids)
          .containsExactly(tlpLow.getId(), tlpMid.getId())
          .doesNotContain(tlpHigh.getId(), papOther.getId());
    }

    @Test
    @DisplayName("given_noClearance_should_returnNoDefinition")
    void given_noClearance_should_returnNoDefinition() throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-assignable-none", Set.of(Capability.ACCESS_MARKING_DEFINITION));
      createPersistedMarkingDefinition(
          tenant.getId(), "TLP", "NOT-ASSIGNABLE", "#AA0000", 61, Instant.now());

      // Act
      List<String> ids = assignableIds(tenant.getId());

      // Assert
      assertThat(ids).isEmpty();
    }

    @Test
    @WithMockUser(isAdmin = true)
    @DisplayName("given_otherAdmin_should_onlyReturnGrantedDefinitions")
    void given_otherAdmin_should_onlyReturnGrantedDefinitions() throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-assignable-admin", Set.of(Capability.ACCESS_MARKING_DEFINITION));
      MarkingDefinition tlp =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "ADMIN-TLP", "#AA0000", 61, Instant.now());
      MarkingDefinition pap =
          createPersistedMarkingDefinition(
              tenant.getId(), "PAP", "ADMIN-PAP", "#0000AA", 61, Instant.now());

      grantToCaller(tlp);

      // Act
      List<String> ids = assignableIds(tenant.getId());

      // Assert
      assertThat(ids).containsExactly(tlp.getId());
    }

    @Test
    @DisplayName("given_tenantBPath_should_excludeTenantADefinition")
    void given_tenantBPath_should_excludeTenantADefinition() throws Exception {
      // Arrange
      Tenant tenantA =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-assignable-cross-a", Set.of(Capability.ACCESS_MARKING_DEFINITION));
      Tenant tenantB =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-assignable-cross-b", Set.of(Capability.ACCESS_MARKING_DEFINITION));
      MarkingDefinition tenantARow =
          createPersistedMarkingDefinition(
              tenantA.getId(), "TLP", "ONLY-IN-TENANT-A", "#0066CC", 61, Instant.now());
      MarkingDefinition tenantBRow =
          createPersistedMarkingDefinition(
              tenantB.getId(), "TLP", "ONLY-IN-TENANT-B", "#CC6600", 61, Instant.now());
      // Cleared for both, so only the tenant scope can exclude the other tenant's row.
      grantToCaller(tenantARow, tenantBRow);

      // Act
      List<String> ids = assignableIds(tenantB.getId());

      // Assert
      assertThat(ids).contains(tenantBRow.getId()).doesNotContain(tenantARow.getId());
    }

    @Test
    @WithMockUser
    @DisplayName("given_noCapability_should_returnClearedDefinitions")
    void given_noCapability_should_returnClearedDefinitions() throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCurrentUser("marking-assignable-no-capability");
      MarkingDefinition held =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-WITHOUT-CAPABILITY", "#00AA00", 61, Instant.now());
      grantToCaller(held);

      // Act
      List<String> ids = assignableIds(tenant.getId());

      // Assert
      assertThat(ids).containsExactly(held.getId());
    }

    private List<String> assignableIds(String tenantId) throws Exception {
      String response =
          mvc.perform(
                  get(URI + "/assignable", tenantId)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      return JsonPath.read(response, "$[*].marking_definition_id");
    }
  }

  @Nested
  @DisplayName("GET /assignable - authentication")
  class AssignableAuthentication {

    @Test
    @DisplayName("given_noAuthentication_should_return401")
    void given_noAuthentication_should_return401() throws Exception {
      // Act & Assert
      mvc.perform(get(URI + "/assignable", Tenant.DEFAULT_TENANT_UUID).with(csrf()))
          .andExpect(status().isUnauthorized());
    }
  }

  @Nested
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_MARKING_DEFINITION,
        Capability.DELETE_MARKING_DEFINITION,
        Capability.ACCESS_MARKING_DEFINITION
      })
  @DisplayName("Write clearance")
  class WriteClearance {

    @Test
    @DisplayName("given_orderAboveOwnClearance_should_forbidCreation")
    void given_orderAboveOwnClearance_should_forbidCreation() throws Exception {
      // Arrange
      Tenant tenant = tenantWithWriteCapabilities("marking-write-create-above");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));

      // Act
      mvc.perform(
              post(URI, tenant.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("TLP", "TLP:ABOVE-CLEARANCE", 63)))
                  .with(csrf()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value(MarkingAboveClearanceException.CODE));

      // Assert
      assertThat(
              repository.existsByTypeAndDefinitionAndTenantIdExcludingId(
                  "TLP", "TLP:ABOVE-CLEARANCE", tenant.getId(), null))
          .isFalse();
    }

    @Test
    @DisplayName("given_freeOrderWithinOwnClearance_should_createDefinition")
    void given_freeOrderWithinOwnClearance_should_createDefinition() throws Exception {
      // Arrange
      Tenant tenant = tenantWithWriteCapabilities("marking-write-create-within");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));

      // Act & Assert
      mvc.perform(
              post(URI, tenant.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("TLP", "TLP:WITHIN-CLEARANCE", 61)))
                  .with(csrf()))
          .andExpect(status().isCreated())
          .andExpect(jsonPath("$.marking_definition_order").value(61));
    }

    @Test
    @DisplayName("given_typeNotInTenant_should_createDefinitionWithoutClearance")
    void given_typeNotInTenant_should_createDefinitionWithoutClearance() throws Exception {
      // Arrange - the caller holds no marking at all.
      Tenant tenant = tenantWithWriteCapabilities("marking-write-create-new-type");

      // Act & Assert
      mvc.perform(
              post(URI, tenant.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("NEWTYPE", "NEWTYPE:HIGH", 999)))
                  .with(csrf()))
          .andExpect(status().isCreated())
          .andExpect(jsonPath("$.marking_definition_type").value("NEWTYPE"));
    }

    @Test
    @DisplayName("given_existingTypeNotHeld_should_forbidCreation")
    void given_existingTypeNotHeld_should_forbidCreation() throws Exception {
      // Arrange - holding TLP says nothing about PAP, which the tenant already has.
      Tenant tenant = tenantWithWriteCapabilities("marking-write-create-unheld-type");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-TOP", "#AA0000", 100, Instant.now()));
      createPersistedMarkingDefinition(
          tenant.getId(), "PAP", "PAP:UNHELD", "#00AA00", 50, Instant.now());

      // Act
      mvc.perform(
              post(URI, tenant.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("PAP", "PAP:LOW", 0)))
                  .with(csrf()))
          .andExpect(status().isForbidden());

      // Assert
      assertThat(
              repository.existsByTypeAndDefinitionAndTenantIdExcludingId(
                  "PAP", "PAP:LOW", tenant.getId(), null))
          .isFalse();
    }

    @Test
    @DisplayName("given_definitionAboveOwnClearance_should_notLowerIt")
    void given_definitionAboveOwnClearance_should_notLowerIt() throws Exception {
      // Arrange - lowering it into the caller's range would grant them every row it marks.
      Tenant tenant = tenantWithWriteCapabilities("marking-write-update-uncleared");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));
      MarkingDefinition uncleared =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "NOT-CLEARED-HIGH", "#AA0000", 63, Instant.now());

      // Act
      mvc.perform(
              put(URI + "/{id}", tenant.getId(), uncleared.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("TLP", "NOT-CLEARED-HIGH", 1)))
                  .with(csrf()))
          .andExpect(status().isNotFound());

      // Assert
      assertThat(repository.findById(uncleared.getId()).orElseThrow().getOrder()).isEqualTo(63);
    }

    @Test
    @DisplayName("given_orderRaisedAboveOwnClearance_should_forbidUpdate")
    void given_orderRaisedAboveOwnClearance_should_forbidUpdate() throws Exception {
      // Arrange - raising the caller's own top level would lock them out of it.
      Tenant tenant = tenantWithWriteCapabilities("marking-write-update-raise");
      MarkingDefinition held =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now());
      grantToCaller(held);

      // Act
      mvc.perform(
              put(URI + "/{id}", tenant.getId(), held.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("TLP", "HELD-MID", 63)))
                  .with(csrf()))
          .andExpect(status().isForbidden());

      // Assert
      assertThat(repository.findById(held.getId()).orElseThrow().getOrder()).isEqualTo(62);
    }

    @Test
    @DisplayName("given_orderAboveOwnClearanceAndHiddenDuplicateName_should_forbidUpdate")
    void given_orderAboveOwnClearanceAndHiddenDuplicateName_should_forbidUpdate() throws Exception {
      // Arrange - a duplicate-name 400 instead of the 403 an unknown name gets would reveal the
      // hidden definition through a request the caller may not make.
      Tenant tenant = tenantWithWriteCapabilities("marking-write-update-hidden-duplicate");
      MarkingDefinition held =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now());
      grantToCaller(held);
      createPersistedMarkingDefinition(
          tenant.getId(), "TLP", "NOT-CLEARED-HIGH", "#AA0000", 63, Instant.now());

      // Act
      mvc.perform(
              put(URI + "/{id}", tenant.getId(), held.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("TLP", "NOT-CLEARED-HIGH", 64)))
                  .with(csrf()))
          .andExpect(status().isForbidden());

      // Assert
      MarkingDefinition reloaded = repository.findById(held.getId()).orElseThrow();
      assertThat(reloaded.getDefinition()).isEqualTo("HELD-MID");
      assertThat(reloaded.getOrder()).isEqualTo(62);
    }

    @Test
    @DisplayName("given_orderLoweredWithinOwnClearance_should_update")
    void given_orderLoweredWithinOwnClearance_should_update() throws Exception {
      // Arrange
      Tenant tenant = tenantWithWriteCapabilities("marking-write-update-lower");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));
      MarkingDefinition covered =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "COVERED-LOW", "#00AA00", 61, Instant.now());

      // Act & Assert
      mvc.perform(
              put(URI + "/{id}", tenant.getId(), covered.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("TLP", "COVERED-LOW", 60)))
                  .with(csrf()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.marking_definition_order").value(60));
    }

    @Test
    @DisplayName("given_definitionAboveOwnClearance_should_notDeleteIt")
    void given_definitionAboveOwnClearance_should_notDeleteIt() throws Exception {
      // Arrange - the delete-time scrub would declassify every row the caller cannot see.
      Tenant tenant = tenantWithWriteCapabilities("marking-write-delete-uncleared");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));
      MarkingDefinition uncleared =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "NOT-CLEARED-HIGH", "#AA0000", 63, Instant.now());

      // Act
      mvc.perform(delete(URI + "/{id}", tenant.getId(), uncleared.getId()).with(csrf()))
          .andExpect(status().isNotFound());

      // Assert
      assertThat(repository.findById(uncleared.getId())).isPresent();
    }

    @Test
    @DisplayName("given_definitionWithinOwnClearance_should_deleteIt")
    void given_definitionWithinOwnClearance_should_deleteIt() throws Exception {
      // Arrange
      Tenant tenant = tenantWithWriteCapabilities("marking-write-delete-covered");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));
      MarkingDefinition covered =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "COVERED-LOW", "#00AA00", 61, Instant.now());

      // Act
      mvc.perform(delete(URI + "/{id}", tenant.getId(), covered.getId()).with(csrf()))
          .andExpect(status().isNoContent());

      // Assert
      assertThat(repository.findById(covered.getId())).isEmpty();
    }

    @Test
    @DisplayName("given_typeAndOrderAlreadyHeld_should_refuseCreation")
    void given_typeAndOrderAlreadyHeld_should_refuseCreation() throws Exception {
      // Arrange
      Tenant tenant = tenantWithWriteCapabilities("marking-unique-order-create");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));

      // Act
      mvc.perform(
              post(URI, tenant.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("TLP", "TLP:SAME-LEVEL", 62)))
                  .with(csrf()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value(DUPLICATE_ORDER_MESSAGE));

      // Assert
      assertThat(
              repository.findByTypeAndDefinitionAndTenantId(
                  "TLP", "TLP:SAME-LEVEL", tenant.getId()))
          .isEmpty();
    }

    @Test
    @DisplayName("given_typeInAnotherCase_should_refuseCreationAtAHeldOrder")
    void given_typeInAnotherCase_should_refuseCreationAtAHeldOrder() throws Exception {
      // Arrange
      Tenant tenant = tenantWithWriteCapabilities("marking-unique-order-case");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));

      // Act & Assert
      mvc.perform(
              post(URI, tenant.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("tlp", "tlp:same-level", 62)))
                  .with(csrf()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value(DUPLICATE_ORDER_MESSAGE));
    }

    @Test
    @DisplayName("given_orderHeldByAnotherType_should_createDefinition")
    void given_orderHeldByAnotherType_should_createDefinition() throws Exception {
      // Arrange
      Tenant tenant = tenantWithWriteCapabilities("marking-unique-order-other-type");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()),
          createPersistedMarkingDefinition(
              tenant.getId(), "PAP", "PAP-CEILING", "#AAAA00", 70, Instant.now()));

      // Act & Assert
      mvc.perform(
              post(URI, tenant.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("PAP", "PAP:AT-TLP-LEVEL", 62)))
                  .with(csrf()))
          .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("given_typeAndOrderHeldInAnotherTenant_should_createDefinition")
    void given_typeAndOrderHeldInAnotherTenant_should_createDefinition() throws Exception {
      // Arrange
      Tenant tenantA = tenantWithWriteCapabilities("marking-unique-order-tenant-a");
      Tenant tenantB = tenantWithWriteCapabilities("marking-unique-order-tenant-b");
      createPersistedMarkingDefinition(
          tenantA.getId(), "ZZLEVEL", "ZZLEVEL:A", "#AAAA00", 62, Instant.now());

      // Act & Assert
      mvc.perform(
              post(URI, tenantB.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("ZZLEVEL", "ZZLEVEL:B", 62)))
                  .with(csrf()))
          .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("given_orderHeldByAnotherDefinition_should_refuseUpdate")
    void given_orderHeldByAnotherDefinition_should_refuseUpdate() throws Exception {
      // Arrange
      Tenant tenant = tenantWithWriteCapabilities("marking-unique-order-update");
      grantToCaller(
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "HELD-MID", "#AAAA00", 62, Instant.now()));
      MarkingDefinition lower =
          createPersistedMarkingDefinition(
              tenant.getId(), "TLP", "COVERED-LOW", "#00AA00", 60, Instant.now());

      // Act
      mvc.perform(
              put(URI + "/{id}", tenant.getId(), lower.getId())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input("TLP", "COVERED-LOW", 62)))
                  .with(csrf()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value(DUPLICATE_ORDER_MESSAGE));

      // Assert
      assertThat(repository.findById(lower.getId()).orElseThrow().getOrder()).isEqualTo(60);
    }

    private Tenant tenantWithWriteCapabilities(String name) throws Exception {
      return tenantIsolationTestHelper.createTenantWithCapabilities(
          name,
          Set.of(
              Capability.MANAGE_MARKING_DEFINITION,
              Capability.DELETE_MARKING_DEFINITION,
              Capability.ACCESS_MARKING_DEFINITION));
    }

    private MarkingDefinitionInput input(String type, String definition, int order) {
      return new MarkingDefinitionInput(type, definition, "#123456", order);
    }
  }

  @Nested
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_MARKING_DEFINITION,
        Capability.ACCESS_MARKING_DEFINITION
      })
  @DisplayName("CSV export and import")
  class ExportAndImport {

    private static final String EXPORT_URI = URI + "/export/csv";
    private static final String IMPORT_URI = URI + "/import/csv";
    private static final String HEADER = "type,definition,color,order\n";

    @Test
    @DisplayName("given_markingsInTwoTenants_should_exportOnlyTheCallersTenantSortedAsCsv")
    void given_markingsInTwoTenants_should_exportOnlyTheCallersTenantSortedAsCsv()
        throws Exception {
      // Arrange
      Tenant tenantA = tenantWithManageAndAccess("marking-export-a");
      Tenant tenantB = tenantWithManageAndAccess("marking-export-b");
      createPersistedMarkingDefinition(
          tenantA.getId(), "ZZEXPORT", "ZZEXPORT:HIGH", "#111111", 62, Instant.now());
      createPersistedMarkingDefinition(
          tenantA.getId(), "ZZEXPORT", "ZZEXPORT:LOW", "#222222", 61, Instant.now());
      createPersistedMarkingDefinition(
          tenantB.getId(), "ZZEXPORT", "ZZEXPORT:OTHER", "#333333", 61, Instant.now());
      MarkingDefinition protectedRow =
          MarkingDefinitionFixture.createProtectedMarkingDefinition(
              "ZZEXPORT", "ZZEXPORT:PROTECTED", 63, "#444444");
      protectedRow.setTenant(entityManager.getReference(Tenant.class, tenantA.getId()));
      repository.save(protectedRow);

      // Act
      List<String[]> rows = parse(export(tenantA.getId(), new SearchPaginationInput()));

      // Assert
      assertThat(rows.get(0))
          .extracting(String::toLowerCase)
          .containsExactly("type", "definition", "color", "order");
      assertThat(rows).allSatisfy(row -> assertThat(row).hasSize(4));
      List<String> definitions = rows.stream().skip(1).map(row -> row[1]).toList();
      assertThat(definitions)
          .contains("ZZEXPORT:LOW", "ZZEXPORT:HIGH", "ZZEXPORT:PROTECTED")
          .doesNotContain("ZZEXPORT:OTHER");
      assertThat(definitions.indexOf("ZZEXPORT:LOW"))
          .isLessThan(definitions.indexOf("ZZEXPORT:HIGH"));
      assertThat(rows.stream().filter(row -> row[1].equals("ZZEXPORT:LOW")).findFirst())
          .get()
          .satisfies(
              row -> assertThat(row).containsExactly("ZZEXPORT", "ZZEXPORT:LOW", "#222222", "61"));
    }

    @Test
    @DisplayName("given_aTextSearch_should_exportExactlyWhatSearchReturnsForTheSameInput")
    void given_aTextSearch_should_exportExactlyWhatSearchReturnsForTheSameInput() throws Exception {
      // Arrange
      Tenant tenant = tenantWithManageAndAccess("marking-export-filter");
      String token = MarkingDefinitionFixture.uniqueSearchToken();
      createPersistedMarkingDefinition(
          tenant.getId(), "ZZFILTER", token + ":A", "#111111", 1, Instant.now());
      createPersistedMarkingDefinition(
          tenant.getId(), "ZZFILTER", token + ":B", "#111111", 2, Instant.now());
      createPersistedMarkingDefinition(
          tenant.getId(), "ZZFILTER", "UNRELATED", "#111111", 3, Instant.now());
      SearchPaginationInput input = new SearchPaginationInput();
      input.setTextSearch(token);

      // Act
      List<String> exported =
          parse(export(tenant.getId(), input)).stream().skip(1).map(row -> row[1]).toList();
      String searched =
          mvc.perform(
                  post(URI + "/search", tenant.getId())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<String> searchedDefinitions =
          JsonPath.read(searched, "$.content[*].marking_definition_definition");
      assertThat(exported)
          .containsExactlyInAnyOrder(token + ":A", token + ":B")
          .containsExactlyInAnyOrderElementsOf(searchedDefinitions);
    }

    @Test
    @DisplayName("given_aValueStartingAFormula_should_exportItNeutralisedAndImportItBackUnchanged")
    void given_aValueStartingAFormula_should_exportItNeutralisedAndImportItBackUnchanged()
        throws Exception {
      // Arrange
      Tenant tenant = tenantWithManageAndAccess("marking-export-roundtrip");
      MarkingDefinition formula =
          createPersistedMarkingDefinition(
              tenant.getId(), "ZZFORMULA", "=1+1", "#444444", 5, Instant.now());
      SearchPaginationInput input = new SearchPaginationInput();
      input.setTextSearch("1+1");

      // Act
      String csv = export(tenant.getId(), input);
      repository.delete(formula);
      entityManager.flush();
      importCsv(tenant.getId(), "markings.csv", csv)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.import_created").value(1));

      // Assert
      assertThat(parse(csv).get(1)[1]).isEqualTo("'=1+1");
      assertThat(repository.findByTypeAndDefinitionAndTenantId("ZZFORMULA", "=1+1", tenant.getId()))
          .isPresent();
    }

    @Test
    @DisplayName("given_nonAsciiDefinitions_should_exportUtf8BytesAndImportThemBackUnchanged")
    void given_nonAsciiDefinitions_should_exportUtf8BytesAndImportThemBackUnchanged()
        throws Exception {
      // Arrange
      Tenant tenant = tenantWithManageAndAccess("marking-export-utf8");
      // One type per row: the caller holds no marking, so a second definition of a type the file
      // just created would be above its clearance.
      List<String> types = List.of("ZZUTF8A", "ZZUTF8B");
      // Upper case, as the platform stores them: create and import both normalise the value.
      List<String> definitions = List.of("CONFIDENTIEL DÉFENSE", "機密 СЕКРЕТ");
      List<MarkingDefinition> persisted = new ArrayList<>();
      for (int i = 0; i < definitions.size(); i++) {
        persisted.add(
            createPersistedMarkingDefinition(
                tenant.getId(), types.get(i), definitions.get(i), "#555555", 1, Instant.now()));
      }

      // Act
      byte[] exported = exportBytes(tenant.getId(), new SearchPaginationInput());
      repository.deleteAll(persisted);
      entityManager.flush();
      importCsv(tenant.getId(), "markings.csv", exported)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.import_created").value(definitions.size()));

      // Assert
      for (int i = 0; i < definitions.size(); i++) {
        assertThat(exported).containsSequence(definitions.get(i).getBytes(StandardCharsets.UTF_8));
        assertThat(
                repository.findByTypeAndDefinitionAndTenantId(
                    types.get(i), definitions.get(i), tenant.getId()))
            .isPresent();
      }
    }

    @Test
    @DisplayName("given_aMixedFile_should_createTheValidRowsAndReportEveryRowWithoutOverwriting")
    void given_aMixedFile_should_createTheValidRowsAndReportEveryRowWithoutOverwriting()
        throws Exception {
      // Arrange - the caller holds no marking, so a row of an existing type is above its clearance.
      Tenant tenant = tenantWithManageAndAccess("marking-import-mixed");
      createPersistedMarkingDefinition(
          tenant.getId(), "ZZMIX", "ZZMIX:X", "#123456", 62, Instant.now());
      String csv =
          HEADER
              + "ZZNEW,ZZNEW:A,#111111,1\n"
              + "ZZNEW,ZZNEW:B,not-a-color,2\n"
              + "ZZMIX,ZZMIX:X,#999999,62\n"
              + "ZZMIX,ZZMIX:X,#123456,62\n"
              + "ZZMIX,ZZMIX:NEW,#123456,63\n";

      // Act
      importCsv(tenant.getId(), "markings.csv", csv)
          // Assert
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.import_created").value(1))
          .andExpect(jsonPath("$.import_skipped").value(3))
          .andExpect(jsonPath("$.import_ignored").value(1))
          .andExpect(jsonPath("$.import_columns[0]").value("type"))
          .andExpect(jsonPath("$.import_rows[0].import_row_status").value("CREATED"))
          .andExpect(jsonPath("$.import_rows[0].import_row_params").isEmpty())
          .andExpect(jsonPath("$.import_rows[1].import_row_position").value(2))
          .andExpect(jsonPath("$.import_rows[1].import_row_reason").value("INVALID_VALUE"))
          .andExpect(jsonPath("$.import_rows[1].import_row_params.column").value("color"))
          .andExpect(jsonPath("$.import_rows[1].import_row_values.color").value("not-a-color"))
          .andExpect(jsonPath("$.import_rows[2].import_row_reason").value("CONFLICT"))
          .andExpect(jsonPath("$.import_rows[2].import_row_params.color").value("#999999"))
          .andExpect(jsonPath("$.import_rows[2].import_row_params.known_color").value("#123456"))
          .andExpect(jsonPath("$.import_rows[2].import_row_message").doesNotExist())
          .andExpect(jsonPath("$.import_rows[3].import_row_status").value("IGNORED"))
          .andExpect(jsonPath("$.import_rows[4].import_row_reason").value("INSUFFICIENT_ACCESS"))
          .andExpect(jsonPath("$..tenant_id").doesNotExist());
      assertThat(repository.findByTypeAndDefinitionAndTenantId("ZZNEW", "ZZNEW:A", tenant.getId()))
          .isPresent();
      assertThat(repository.findByTypeAndDefinitionAndTenantId("ZZNEW", "ZZNEW:B", tenant.getId()))
          .isEmpty();
      MarkingDefinition untouched =
          repository.findByTypeAndDefinitionAndTenantId("ZZMIX", "ZZMIX:X", tenant.getId()).get();
      assertThat(untouched.getColor()).isEqualTo("#123456");
      assertThat(untouched.getOrder()).isEqualTo(62);
    }

    @Test
    @DisplayName("given_unacceptableFiles_should_refuseThemAndCreateNothing")
    void given_unacceptableFiles_should_refuseThemAndCreateNothing() throws Exception {
      // Arrange
      Tenant tenant = tenantWithManageAndAccess("marking-import-refused");
      long countBefore = repository.count();

      // Act & Assert
      importCsv(tenant.getId(), "markings.txt", HEADER + "ZZREFUSED,ZZREFUSED:A,#111111,1\n")
          .andExpect(status().isUnsupportedMediaType());
      importCsv(tenant.getId(), "markings.csv", "x".repeat(1024 * 1024 + 1))
          .andExpect(status().isBadRequest());
      importCsv(tenant.getId(), "markings.csv", HEADER).andExpect(status().isBadRequest());
      importCsv(tenant.getId(), "markings.csv", "type,definition,color\nA,B,#111111\n")
          .andExpect(status().isBadRequest());
      assertThat(repository.count()).isEqualTo(countBefore);
    }

    @Test
    @DisplayName("given_theSameKeyInAnotherTenant_should_createItWithoutAConflict")
    void given_theSameKeyInAnotherTenant_should_createItWithoutAConflict() throws Exception {
      // Arrange
      Tenant tenantA = tenantWithManageAndAccess("marking-import-iso-a");
      Tenant tenantB = tenantWithManageAndAccess("marking-import-iso-b");
      createPersistedMarkingDefinition(
          tenantB.getId(), "ZZISO", "ZZISO:SHARED", "#111111", 5, Instant.now());

      // Act
      importCsv(tenantA.getId(), "markings.csv", HEADER + "ZZISO,ZZISO:SHARED,#222222,7\n")
          // Assert
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.import_created").value(1))
          .andExpect(jsonPath("$.import_skipped").value(0))
          .andExpect(jsonPath("$.import_ignored").value(0));
      assertThat(
              repository.findByTypeAndDefinitionAndTenantId(
                  "ZZISO", "ZZISO:SHARED", tenantA.getId()))
          .get()
          .satisfies(created -> assertThat(created.getOrder()).isEqualTo(7));
    }

    private Tenant tenantWithManageAndAccess(String name) throws Exception {
      return tenantIsolationTestHelper.createTenantWithCapabilities(
          name, Set.of(Capability.MANAGE_MARKING_DEFINITION, Capability.ACCESS_MARKING_DEFINITION));
    }
  }

  @Nested
  @WithMockUser(withCapabilities = Capability.BYPASS, autoJoinDefaultTenant = true)
  @DisplayName("Writes with the MARKING preview feature off")
  class FeatureOff {

    @Autowired private OpenAEVConfig openAEVConfig;
    @Autowired private CacheManager cacheManager;

    private String originalDevFeatures;

    @BeforeEach
    void turnTheFeatureOff() {
      originalDevFeatures = openAEVConfig.getEnabledDevFeatures();
      setDevFeatures("");
    }

    @AfterEach
    void restoreTheFeature() {
      setDevFeatures(originalDevFeatures);
    }

    // A BYPASS caller passes every capability check: only the feature check refuses these writes.
    // Update and delete already answer 404 to it with the feature off (it is cleared for no
    // marking); only the root user reaches them, and no test signs in as the root user.
    @ParameterizedTest
    @ValueSource(strings = {"create", "stix"})
    @DisplayName("given_theFeatureOff_should_refuseEveryWriteAsNotFound")
    void given_theFeatureOff_should_refuseEveryWriteAsNotFound(String write) throws Exception {
      // Arrange
      String body = asJsonString(new MarkingDefinitionInput("ZZOFF", "ZZOFF:TWO", "#222222", 2));
      var request =
          "create".equals(write)
              ? post(URI, Tenant.DEFAULT_TENANT_UUID).content(body)
              : post(URI + "/stix", Tenant.DEFAULT_TENANT_UUID).content("{\"objects\":[]}");

      // Act & Assert
      mvc.perform(request.contentType(MediaType.APPLICATION_JSON).with(csrf()))
          .andExpect(status().isNotFound());
    }

    private void setDevFeatures(String value) {
      openAEVConfig.setEnabledDevFeatures(value);
      if (cacheManager.getCache("global") != null) {
        cacheManager.getCache("global").clear();
      }
    }
  }

  @Nested
  @WithMockUser(withCapabilities = Capability.ACCESS_MARKING_DEFINITION)
  @DisplayName("CSV export and import - read-only caller")
  class ExportAndImportReadOnly {

    @Test
    @DisplayName("given_accessWithoutManage_should_exportButRefuseTheImport")
    void given_accessWithoutManage_should_exportButRefuseTheImport() throws Exception {
      // Arrange
      Tenant tenant =
          tenantIsolationTestHelper.createTenantWithCapabilities(
              "marking-readonly-csv", Set.of(Capability.ACCESS_MARKING_DEFINITION));

      // Act & Assert
      export(tenant.getId(), new SearchPaginationInput());
      importCsv(
              tenant.getId(),
              "markings.csv",
              "type,definition,color,order\nZZRO,ZZRO:A,#111111,1\n")
          .andExpect(status().isForbidden());
      assertThat(repository.findByTypeAndDefinitionAndTenantId("ZZRO", "ZZRO:A", tenant.getId()))
          .isEmpty();
    }
  }

  @Nested
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("CSV export and import - caller without capability")
  class ExportAndImportWithoutCapability {

    @Test
    @DisplayName("given_noCapability_should_refuseBothEndpoints")
    void given_noCapability_should_refuseBothEndpoints() throws Exception {
      // Act & Assert
      mvc.perform(
              post(URI + "/export/csv", Tenant.DEFAULT_TENANT_UUID)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(new SearchPaginationInput()))
                  .with(csrf()))
          .andExpect(status().isForbidden());
      importCsv(
              Tenant.DEFAULT_TENANT_UUID,
              "markings.csv",
              "type,definition,color,order\nZZNONE,ZZNONE:A,#111111,1\n")
          .andExpect(status().isForbidden());
    }
  }

  private String export(String tenantId, SearchPaginationInput input) throws Exception {
    return new String(exportBytes(tenantId, input), StandardCharsets.UTF_8);
  }

  private byte[] exportBytes(String tenantId, SearchPaginationInput input) throws Exception {
    return mvc.perform(
            post(URI + "/export/csv", tenantId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .with(csrf()))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith("text/csv"))
        .andExpect(
            header()
                .string(
                    "Content-Disposition",
                    matchesPattern("attachment; filename=MarkingDefinitions\\d{12}\\.csv")))
        .andReturn()
        .getResponse()
        .getContentAsByteArray();
  }

  private List<String[]> parse(String csv) throws Exception {
    return new CSVReaderBuilder(new StringReader(csv)).build().readAll();
  }

  private ResultActions importCsv(String tenantId, String filename, String content)
      throws Exception {
    return importCsv(tenantId, filename, content.getBytes(StandardCharsets.UTF_8));
  }

  private ResultActions importCsv(String tenantId, String filename, byte[] content)
      throws Exception {
    return mvc.perform(
        multipart(URI + "/import/csv", tenantId)
            .file(new MockMultipartFile("file", filename, "text/csv", content))
            .with(csrf()));
  }

  /**
   * Grants the markings to the caller through a group: the assigned check, the assignable list and
   * the writes only reach the definitions the caller's clearance covers.
   */
  private void grantToCaller(MarkingDefinition... markings) {
    Group group = TenantGroupFixture.getGroup("marking-clearance-" + uniqueDefinition());
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    group.getMarkings().addAll(List.of(markings));
    tenantGroupComposer.forGroup(group).persist();
    entityManager.flush();
    markingClearanceCacheManager.evictForUser(testUserHolder.get().getId());
  }

  /**
   * Covers {@code marking} through a higher definition of its type rather than a direct grant: a
   * grant is itself an assignment, which would skew an assigned check.
   */
  private void grantCeilingAbove(String tenantId, MarkingDefinition marking) {
    grantToCaller(
        createPersistedMarkingDefinition(
            tenantId,
            marking.getType(),
            uniqueDefinition(),
            "#000000",
            marking.getOrder() + 1,
            Instant.now()));
  }

  private MarkingDefinition createPersistedMarkingDefinition(
      String tenantId, String type, String definition, String color, int order, Instant createdAt) {
    MarkingDefinition markingDefinition =
        MarkingDefinitionFixture.createMarkingDefinition(type, definition, order, color, createdAt);
    markingDefinition.setTenant(entityManager.getReference(Tenant.class, tenantId));
    return repository.save(markingDefinition);
  }
}
