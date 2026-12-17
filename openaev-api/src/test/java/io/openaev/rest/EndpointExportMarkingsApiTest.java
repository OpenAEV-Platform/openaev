package io.openaev.rest;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opencsv.CSVReader;
import io.openaev.IntegrationTest;
import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Group;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.utils.CsvType;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(withCapabilities = {Capability.ACCESS_ASSETS})
@DisplayName("Endpoint CSV export with markings")
class EndpointExportMarkingsApiTest extends IntegrationTest {

  private static final String EXPORT_URI = "/api/mappers/export/csv?csvType=" + CsvType.ENDPOINTS;
  private static final int MARKINGS_COLUMN = 13;

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private MarkingClearanceCacheManager clearanceCache;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private String tenantId;
  private MarkingDefinition tlp;
  private MarkingDefinition pap;

  @BeforeEach
  void setUp() {
    jdbc = new JdbcTemplate(dataSource);
    tenantGroupComposer.reset();
    endpointComposer.reset();
    markingDefinitionComposer.reset();

    tenantId = Tenant.DEFAULT_TENANT_UUID;
    User user = testUserHolder.get();
    tenantRepository.addUserToTenant(user.getId(), tenantId);
    tenantMembershipCacheManager.evict(user.getId(), tenantId);

    tlp = marking(MarkingDefinition.TYPE_TLP, 60);
    pap = marking("PAP", 70);

    Group group =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup("endpoint-export-" + uniqueDefinition()))
            .persist()
            .get();
    group.setUsers(new ArrayList<>(List.of(user)));
    groupRepository.save(group);
    entityManager.flush();
    for (MarkingDefinition marking : List.of(tlp, pap)) {
      jdbc.update(
          "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)",
          group.getId(),
          marking.getId());
    }
    clearanceCache.evictForUser(user.getId());
  }

  @Nested
  @DisplayName("Export with markings")
  class ExportWithMarkings {

    @Test
    @DisplayName("given an endpoint with two markings, should export both in its marking cell")
    void given_endpointWithTwoMarkings_should_exportBothInCell() throws Exception {
      // Arrange
      Endpoint endpoint = endpoint(tlp.getId(), pap.getId());

      // Act
      String cell = markingCellOf(endpoint.getName());

      // Assert
      assertThatJson(cell).isArray().hasSize(2);
      assertThatJson(cell).node("[0].marking_definition_type").isString().isEqualTo("PAP");
      assertThatJson(cell)
          .node("[0].marking_definition_definition")
          .isString()
          .isEqualTo(pap.getDefinition());
      assertThatJson(cell).node("[0].marking_definition_order").isString().isEqualTo("70");
      assertThatJson(cell)
          .node("[0].marking_definition_color")
          .isString()
          .isEqualTo(pap.getColor());
      assertThatJson(cell)
          .node("[1].marking_definition_type")
          .isString()
          .isEqualTo(MarkingDefinition.TYPE_TLP);
    }

    @Test
    @DisplayName("given an endpoint without marking, should export an empty marking cell")
    void given_endpointWithoutMarking_should_exportEmptyCell() throws Exception {
      // Arrange
      Endpoint endpoint = endpoint();

      // Act
      String cell = markingCellOf(endpoint.getName());

      // Assert
      assertEquals("", cell);
    }

    @Test
    @DisplayName("given the marking feature off, should export no marking column")
    void given_markingFlagOff_should_exportNoMarkingColumn() throws Exception {
      // Arrange
      Endpoint endpoint = endpoint(tlp.getId());
      String features = openAEVConfig.getEnabledDevFeatures();
      setDevFeatures("");

      try {
        // Act
        List<String[]> lines = exportLines();

        // Assert
        assertEquals(MARKINGS_COLUMN, lines.getFirst().length);
        assertEquals(MARKINGS_COLUMN, lineOf(lines, endpoint.getName()).length);
      } finally {
        setDevFeatures(features);
      }
    }
  }

  private MarkingDefinition marking(String type, int order) {
    return markingDefinitionComposer
        .forMarkingDefinition(createMarkingDefinition(type, uniqueDefinition(), order, "#c62828"))
        .withTenantId(tenantId)
        .persist()
        .get();
  }

  private Endpoint endpoint(String... markingIds) {
    Endpoint endpoint =
        endpointComposer
            .forEndpoint(EndpointFixture.createEndpoint("endpoint-export-" + uniqueDefinition()))
            .persist()
            .get();
    entityManager.flush();
    jdbc.update(
        "UPDATE assets SET marking_ids = ? WHERE asset_id = ?",
        (Object) markingIds,
        endpoint.getId());
    entityManager.clear();
    return endpoint;
  }

  private String markingCellOf(String endpointName) throws Exception {
    return lineOf(exportLines(), endpointName)[MARKINGS_COLUMN];
  }

  private static String[] lineOf(List<String[]> lines, String endpointName) {
    return lines.stream().filter(line -> endpointName.equals(line[0])).findFirst().orElseThrow();
  }

  // The header first, then one line per endpoint.
  private List<String[]> exportLines() throws Exception {
    String csv =
        mvc.perform(
                post(EXPORT_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(new SearchPaginationInput()))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    try (CSVReader reader = new CSVReader(new StringReader(csv))) {
      return reader.readAll();
    }
  }

  // The flag service caches its answer: a mocked one would also answer the stream threads.
  private void setDevFeatures(String value) {
    openAEVConfig.setEnabledDevFeatures(value);
    Cache cache = cacheManager.getCache("global");
    if (cache != null) {
      cache.clear();
    }
  }
}
