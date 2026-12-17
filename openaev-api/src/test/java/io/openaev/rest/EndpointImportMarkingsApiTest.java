package io.openaev.rest;

import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_ARCH;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_CATEGORY;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_DESCRIPTION;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_HOSTNAME;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_INTERNET_FACING;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_IPS;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_IS_EOL;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_MAC_ADDRESSES;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_MARKING_DEFINITIONS;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_NAME;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_PLATFORM;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_SUBCATEGORY;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_TAGS;
import static io.openaev.rest.asset.endpoint.form.EndpointExportImport.COLUMN_URL;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.createMarkingDefinition;
import static io.openaev.utils.fixtures.MarkingDefinitionFixture.uniqueDefinition;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.config.OpenAEVConfig;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Group;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.GroupRepository;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.MarkingDefinitionComposer;
import io.openaev.utils.fixtures.composers.TenantGroupComposer;
import io.openaev.utils.fixtures.tenants.TenantComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(
    withCapabilities = {
      Capability.MANAGE_ASSETS,
      Capability.MANAGE_MARKING_ASSIGNMENT,
      Capability.MANAGE_MARKING_DEFINITION,
      Capability.MANAGE_TENANT_SETTINGS
    })
@DisplayName("Endpoint CSV import with markings")
class EndpointImportMarkingsApiTest extends IntegrationTest {

  private static final String IMPORT_URI =
      "/api/tenants/{tenantId}/mappers/import/csv?csvType=ENDPOINTS";
  private static final String HEADER =
      "asset_name,asset_description,asset_hostname,asset_ips,endpoint_platform,endpoint_arch,"
          + "asset_mac_addresses,asset_tags,endpoint_is_eol,asset_category,asset_subcategory,"
          + "asset_url,asset_internet_facing,asset_marking_definitions";

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private GroupRepository groupRepository;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private MarkingDefinitionComposer markingDefinitionComposer;
  @Autowired private TenantComposer tenantComposer;
  @Autowired private MarkingClearanceCacheManager clearanceCache;
  @Autowired private OpenAEVConfig openAEVConfig;
  @Autowired private CacheManager cacheManager;
  @MockitoSpyBean private MarkingDefinitionService markingDefinitionService;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private String tenantId;
  private User user;
  private Group group;
  // The caller holds TLP up to order 60.
  private MarkingDefinition held;
  private MarkingDefinition above;

  @BeforeEach
  void setUp() {
    jdbc = new JdbcTemplate(dataSource);
    tenantGroupComposer.reset();
    markingDefinitionComposer.reset();
    tenantComposer.reset();

    tenantId = Tenant.DEFAULT_TENANT_UUID;
    user = testUserHolder.get();
    tenantRepository.addUserToTenant(user.getId(), tenantId);
    tenantMembershipCacheManager.evict(user.getId(), tenantId);

    held = marking(MarkingDefinition.TYPE_TLP, uniqueDefinition(), 60, "#c62828", tenantId);
    above = marking(MarkingDefinition.TYPE_TLP, uniqueDefinition(), 70, "#c62828", tenantId);

    group =
        tenantGroupComposer
            .forGroup(TenantGroupFixture.getGroup("endpoint-import-" + uniqueDefinition()))
            .persist()
            .get();
    group.setUsers(new ArrayList<>(List.of(user)));
    groupRepository.save(group);
    entityManager.flush();
    jdbc.update(
        "INSERT INTO groups_markings (group_id, marking_id) VALUES (?, ?)",
        group.getId(),
        held.getId());
    clearanceCache.evictForUser(user.getId());
  }

  @Nested
  @DisplayName("Markings of the imported endpoints")
  class Markings {

    @Test
    @DisplayName("given a marking the tenant holds identically, should reuse it without duplicate")
    void given_identicalMarking_should_reuseWithoutDuplicate() throws Exception {
      // Arrange
      String name = endpointName();
      int markingsBefore = markingCount();

      // Act
      String report = importCsv(row(name, cellOf(held))).andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report).node("endpoint_import_report.import_created").isEqualTo(1);
      assertArrayEquals(new String[] {held.getId()}, markingsOf(name));
      assertEquals(markingsBefore, markingCount());
    }

    @Test
    @DisplayName("given a missing marking, should create it and list it as created")
    void given_missingMarking_should_createItAndListItInCreatedMarkings() throws Exception {
      // Arrange
      String name = endpointName();
      String definition = uniqueDefinition();
      String cell = cell(MarkingDefinition.TYPE_TLP, definition, "#123456", 50);

      // Act
      String report = importCsv(row(name, cell)).andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report).node("endpoint_import_report.import_created").isEqualTo(1);
      assertThatJson(report)
          .node("endpoint_import_created_markings[0].marking_definition_definition")
          .isString()
          .isEqualTo(definition.toUpperCase());
      String createdId =
          jdbc.queryForObject(
              "SELECT marking_definition_id FROM marking_definitions"
                  + " WHERE marking_definition_definition = ? AND tenant_id = ?",
              String.class,
              definition.toUpperCase(),
              tenantId);
      assertThatJson(report)
          .node("endpoint_import_created_markings[0].marking_definition_id")
          .isEqualTo(createdId);
      assertArrayEquals(new String[] {createdId}, markingsOf(name));
    }

    @Test
    @DisplayName("given a marking of another order, should skip the endpoint and keep the marking")
    void given_orderConflict_should_skipEndpointAndKeepExistingMarking() throws Exception {
      // Arrange
      String name = endpointName();
      String cell = cell(held.getType(), held.getDefinition(), held.getColor(), 40);

      // Act
      String report = importCsv(row(name, cell)).andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_status")
          .isString()
          .isEqualTo("SKIPPED");
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_reason")
          .isString()
          .isEqualTo("CONFLICT");
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_params.marking_definition")
          .isString()
          .isEqualTo(held.getDefinition());
      assertEquals(0, endpointsNamed(name));
      assertEquals(
          60,
          jdbc.queryForObject(
              "SELECT marking_definition_order FROM marking_definitions"
                  + " WHERE marking_definition_id = ?",
              Integer.class,
              held.getId()));
    }

    @Test
    @DisplayName("given a marking of another colour, should skip the endpoint")
    void given_colorConflict_should_skipEndpoint() throws Exception {
      // Arrange
      String name = endpointName();
      String cell = cell(held.getType(), held.getDefinition(), "#000000", held.getOrder());

      // Act
      String report = importCsv(row(name, cell)).andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_reason")
          .isString()
          .isEqualTo("CONFLICT");
      assertEquals(0, endpointsNamed(name));
    }

    @Test
    @DisplayName("given a marking above the caller's clearance, should skip the endpoint")
    void given_markingAboveClearance_should_skip() throws Exception {
      // Arrange
      String name = endpointName();

      // Act
      String report = importCsv(row(name, cellOf(above))).andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_reason")
          .isString()
          .isEqualTo("INSUFFICIENT_ACCESS");
      assertEquals(0, endpointsNamed(name));
    }

    @Test
    @DisplayName(
        "given another version of a new marking committed after the preview, should skip the"
            + " endpoint")
    void given_competingVersionCommittedAfterPreview_should_skipEndpoint() throws Exception {
      // Arrange
      String name = endpointName();
      String definition = uniqueDefinition();
      doAnswer(
              invocation -> {
                Object preview = invocation.callRealMethod();
                marking(MarkingDefinition.TYPE_TLP, definition, 40, "#c62828", tenantId);
                return preview;
              })
          .when(markingDefinitionService)
          .previewAll(anyString(), anyString(), anyList());

      // Act
      String report =
          importCsv(row(name, cell(MarkingDefinition.TYPE_TLP, definition, "#c62828", 50)))
              .andExpect(status().isOk())
              .body();

      // Assert
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_reason")
          .isString()
          .isEqualTo("CONFLICT");
      assertEquals(0, endpointsNamed(name));
    }

    @Test
    @DisplayName("given a new type the caller would not hold, should skip and create nothing")
    void given_newTypeCallerWouldNotHold_should_skipAndNotCreate() throws Exception {
      // Arrange
      String name = endpointName();
      String type = uniqueType();
      int markingsBefore = markingCount();

      // Act
      String report =
          importCsv(row(name, cell(type, type + ":RED", "#ff0000", 4)))
              .andExpect(status().isOk())
              .body();

      // Assert
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_params.cannot_assign")
          .isString()
          .isEqualTo("true");
      assertEquals(0, endpointsNamed(name));
      assertEquals(markingsBefore, markingCount());
    }

    @Test
    @DisplayName("given a new type and a caller in a group receiving new markings, should import")
    void given_newTypeCallerReceivesNewMarkings_should_import() throws Exception {
      // Arrange
      group.setAutoNewMarking(true);
      groupRepository.save(group);
      entityManager.flush();
      String name = endpointName();
      String type = uniqueType();

      // Act
      String report =
          importCsv(row(name, cell(type, type + ":RED", "#ff0000", 4)))
              .andExpect(status().isOk())
              .body();

      // Assert
      assertThatJson(report).node("endpoint_import_report.import_created").isEqualTo(1);
      assertEquals(1, markingsOf(name).length);
    }

    @Test
    @DisplayName("given a marking that exists only in another tenant, should create it here")
    void given_sameMarkingOnlyInAnotherTenant_should_createItHere() throws Exception {
      // Arrange
      Tenant other =
          tenantComposer
              .forTenant(TenantFixture.getTenant("import-" + uniqueDefinition()))
              .persist()
              .get();
      String definition = uniqueDefinition();
      MarkingDefinition elsewhere =
          marking(MarkingDefinition.TYPE_TLP, definition, 50, "#123456", other.getId());
      String name = endpointName();

      // Act
      importCsv(row(name, cellOf(elsewhere))).andExpect(status().isOk());

      // Assert
      String[] markings = markingsOf(name);
      assertEquals(1, markings.length);
      assertTrue(!elsewhere.getId().equals(markings[0]));
    }
  }

  @Nested
  @DisplayName("Rights of the caller")
  class Rights {

    @Test
    @WithMockUser(
        withCapabilities = {
          Capability.MANAGE_ASSETS,
          Capability.MANAGE_MARKING_ASSIGNMENT,
          Capability.MANAGE_TENANT_SETTINGS
        })
    @DisplayName("given no marking definition capability, should skip endpoints needing a creation")
    void given_noDefinitionCapability_should_skipEndpointsNeedingCreation() throws Exception {
      // Arrange
      String name = endpointName();
      String cell = cell(MarkingDefinition.TYPE_TLP, uniqueDefinition(), "#123456", 50);

      // Act
      String report = importCsv(row(name, cell)).andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_params.missing_capability")
          .isString()
          .isEqualTo("MANAGE_MARKING_DEFINITION");
      assertEquals(0, endpointsNamed(name));
    }

    @Test
    @WithMockUser(
        withCapabilities = {
          Capability.MANAGE_ASSETS,
          Capability.MANAGE_MARKING_DEFINITION,
          Capability.MANAGE_TENANT_SETTINGS
        })
    @DisplayName("given no assignment capability, should import only the unmarked endpoints")
    void given_noAssignmentCapability_should_importOnlyUnmarkedEndpoints() throws Exception {
      // Arrange
      String marked = endpointName();
      String unmarked = endpointName();

      // Act
      String report =
          importCsv(row(marked, cellOf(held)), row(unmarked, "")).andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report).node("endpoint_import_report.import_created").isEqualTo(1);
      assertEquals(0, endpointsNamed(marked));
      assertEquals(1, endpointsNamed(unmarked));
    }
  }

  @Nested
  @DisplayName("Files")
  class Files {

    static Stream<Arguments> badRows() {
      return Stream.of(
          Arguments.of(COLUMN_NAME, "", "MISSING_FIELD"),
          Arguments.of(COLUMN_TAGS, "[\"prod\"]", "INVALID_VALUE"),
          Arguments.of(COLUMN_TAGS, "[{\"tag_color\":\"#ffffff\"}]", "INVALID_VALUE"),
          Arguments.of(COLUMN_IPS, "[\"1.1.1\"]", "INVALID_VALUE"),
          Arguments.of(COLUMN_IPS, "not json", "INVALID_VALUE"),
          Arguments.of(COLUMN_IPS, "[null]", "INVALID_VALUE"),
          Arguments.of(COLUMN_MAC_ADDRESSES, "[null]", "INVALID_VALUE"),
          Arguments.of(COLUMN_HOSTNAME, "bad host", "INVALID_VALUE"),
          Arguments.of(COLUMN_SUBCATEGORY, "WORKSTATION", "INVALID_VALUE"));
    }

    @ParameterizedTest(name = "{0} = {1}")
    @MethodSource("badRows")
    @DisplayName("given a row with a bad cell, should skip only that row and name the column")
    void given_badCell_should_skipOnlyThatRow(String column, String value, String reason)
        throws Exception {
      // Arrange
      String bad = endpointName();
      String good = endpointName();
      Map<String, String> cells = new HashMap<>(Map.of(COLUMN_NAME, bad));
      cells.put(column, value);

      // Act
      String report = importCsv(rowOf(cells), row(good, "")).andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_status")
          .isString()
          .isEqualTo("SKIPPED");
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_reason")
          .isString()
          .isEqualTo(reason);
      assertThatJson(report)
          .node("endpoint_import_report.import_rows[0].import_row_params.column")
          .isString()
          .isEqualTo(column);
      assertEquals(0, endpointsNamed(bad));
      assertEquals(1, endpointsNamed(good));
    }

    @Test
    @DisplayName(
        "given text cells neutralised by the skipped-rows download, should import them as typed")
    void given_neutralisedTextCells_should_importThemAsTyped() throws Exception {
      // Arrange
      String name = endpointName();

      // Act
      importCsv(rowOf(Map.of(COLUMN_NAME, name, COLUMN_DESCRIPTION, "'- Domain controller")))
          .andExpect(status().isOk());

      // Assert
      entityManager.flush();
      assertEquals(
          "- Domain controller",
          jdbc.queryForObject(
              "SELECT asset_description FROM assets WHERE asset_name = ?", String.class, name));
    }

    @Test
    @DisplayName("given a backslash in a text cell, should import it as typed")
    void given_backslashInTextCell_should_importItAsTyped() throws Exception {
      // Arrange
      String name = endpointName();

      // Act
      importCsv(rowOf(Map.of(COLUMN_NAME, name, COLUMN_DESCRIPTION, "C:\\temp\\new")))
          .andExpect(status().isOk());

      // Assert
      entityManager.flush();
      assertEquals(
          "C:\\temp\\new",
          jdbc.queryForObject(
              "SELECT asset_description FROM assets WHERE asset_name = ?", String.class, name));
    }

    @Test
    @DisplayName("given a file in the 13-column format, should import without markings")
    void given_oldThirteenColumnFile_should_importWithoutMarkings() throws Exception {
      // Arrange
      String name = endpointName();
      String header = HEADER.substring(0, HEADER.lastIndexOf(','));
      String line = row(name, "");
      line = line.substring(0, line.lastIndexOf(','));

      // Act
      String report = importFile(header + "\n" + line + "\n").andExpect(status().isOk()).body();

      // Assert
      assertThatJson(report).node("endpoint_import_report.import_created").isEqualTo(1);
      assertEquals(0, markingsOf(name).length);
    }

    @Test
    @DisplayName("given the marking feature off and a marked file, should refuse it")
    void given_markingFlagOffAndMarkedFile_should_return400() throws Exception {
      // Arrange
      String name = endpointName();
      String features = openAEVConfig.getEnabledDevFeatures();
      setDevFeatures("");

      try {
        // Act / Assert
        importCsv(row(name, cellOf(held))).andExpect(status().isBadRequest());
        assertEquals(0, endpointsNamed(name));
      } finally {
        setDevFeatures(features);
      }
    }

    @ParameterizedTest(name = "{0} = {1}")
    @MethodSource("badRows")
    @DisplayName("given the marking feature off and a bad row, should refuse the whole file")
    void given_markingFlagOffAndBadCell_should_refuseFile(
        String column, String value, String reason) throws Exception {
      // Arrange
      String good = endpointName();
      Map<String, String> cells = new HashMap<>(Map.of(COLUMN_NAME, endpointName()));
      cells.put(column, value);
      String features = openAEVConfig.getEnabledDevFeatures();
      setDevFeatures("");

      try {
        // Act / Assert
        importCsv(row(good, ""), rowOf(cells)).andExpect(status().isBadRequest());
        assertEquals(0, endpointsNamed(good));
      } finally {
        setDevFeatures(features);
      }
    }

    @Test
    @DisplayName("given the marking feature off and an unmarked file, should import it")
    void given_markingFlagOffAndUnmarkedFile_should_importIt() throws Exception {
      // Arrange
      String name = endpointName();
      String features = openAEVConfig.getEnabledDevFeatures();
      setDevFeatures("");

      try {
        // Act
        importCsv(rowOf(Map.of(COLUMN_NAME, name, COLUMN_HOSTNAME, "dc-01")))
            .andExpect(status().isOk());

        // Assert
        entityManager.flush();
        assertEquals(
            "dc-01",
            jdbc.queryForObject(
                "SELECT asset_hostname FROM assets WHERE asset_name = ?", String.class, name));
      } finally {
        setDevFeatures(features);
      }
    }

    @Test
    @DisplayName("given the skipped rows downloaded and fixed, should import them")
    void given_skippedRowsFixed_should_reimport() throws Exception {
      // Arrange
      String name = endpointName();
      String conflicting = cell(held.getType(), held.getDefinition(), held.getColor(), 40);
      JsonNode first =
          objectMapper.readTree(
              importCsv(row(name, conflicting)).andExpect(status().isOk()).body());
      JsonNode columns = first.at("/endpoint_import_report/import_columns");
      JsonNode values = first.at("/endpoint_import_report/import_rows/0/import_row_values");

      // Act: the user rebuilds the file from the download and fixes the order
      List<String> header = new ArrayList<>();
      List<String> cells = new ArrayList<>();
      columns.forEach(
          column -> {
            header.add(column.asText());
            String value = values.path(column.asText()).asText("");
            if (COLUMN_MARKING_DEFINITIONS.equals(column.asText())) {
              value = cellOf(held);
            }
            cells.add("\"" + value.replace("\"", "\"\"") + "\"");
          });
      String second =
          importFile(String.join(",", header) + "\n" + String.join(",", cells) + "\n")
              .andExpect(status().isOk())
              .body();

      // Assert
      assertThatJson(second).node("endpoint_import_report.import_created").isEqualTo(1);
      assertArrayEquals(new String[] {held.getId()}, markingsOf(name));
    }
  }

  // -- Helpers --

  private MarkingDefinition marking(
      String type, String definition, int order, String color, String inTenant) {
    return markingDefinitionComposer
        .forMarkingDefinition(createMarkingDefinition(type, definition, order, color))
        .withTenantId(inTenant)
        .persist()
        .get();
  }

  private static String uniqueType() {
    return "T" + uniqueDefinition().substring("MARKING:".length());
  }

  private static String endpointName() {
    return "endpoint-import-" + uniqueDefinition();
  }

  private String cellOf(MarkingDefinition marking) {
    return cell(marking.getType(), marking.getDefinition(), marking.getColor(), marking.getOrder());
  }

  private static String cell(String type, String definition, String color, int order) {
    return "[{\"marking_definition_type\":\"%s\",\"marking_definition_definition\":\"%s\",\"marking_definition_color\":\"%s\",\"marking_definition_order\":\"%d\"}]"
        .formatted(type, definition, color, order);
  }

  private static String row(String name, String markingCell) {
    return rowOf(Map.of(COLUMN_NAME, name, COLUMN_MARKING_DEFINITIONS, markingCell));
  }

  // A valid endpoint row, with the given cells in place of the defaults.
  private static String rowOf(Map<String, String> cells) {
    Map<String, String> row = new LinkedHashMap<>();
    row.put(COLUMN_NAME, "");
    row.put(COLUMN_DESCRIPTION, "desc");
    row.put(COLUMN_HOSTNAME, "host");
    row.put(COLUMN_IPS, "[\"1.1.1.1\"]");
    row.put(COLUMN_PLATFORM, "Windows");
    row.put(COLUMN_ARCH, "x86_64");
    row.put(COLUMN_MAC_ADDRESSES, "[]");
    row.put(COLUMN_TAGS, "[]");
    row.put(COLUMN_IS_EOL, "false");
    row.put(COLUMN_CATEGORY, "");
    row.put(COLUMN_SUBCATEGORY, "");
    row.put(COLUMN_URL, "");
    row.put(COLUMN_INTERNET_FACING, "");
    row.put(COLUMN_MARKING_DEFINITIONS, "");
    row.putAll(cells);
    return row.values().stream()
        .map(value -> "\"" + value.replace("\"", "\"\"") + "\"")
        .collect(Collectors.joining(","));
  }

  private Result importCsv(String... rows) throws Exception {
    return importFile(HEADER + "\n" + String.join("\n", rows) + "\n");
  }

  private Result importFile(String content) throws Exception {
    MockMultipartFile file =
        new MockMultipartFile(
            "file", "endpoints.csv", "text/csv", content.getBytes(StandardCharsets.UTF_8));
    return new Result(mvc.perform(multipart(IMPORT_URI, tenantId).file(file).with(csrf())));
  }

  private final class Result {
    private final ResultActions actions;

    private Result(ResultActions actions) {
      this.actions = actions;
    }

    private Result andExpect(org.springframework.test.web.servlet.ResultMatcher matcher)
        throws Exception {
      actions.andExpect(matcher);
      return this;
    }

    private String body() throws Exception {
      return actions.andReturn().getResponse().getContentAsString();
    }
  }

  private int endpointsNamed(String name) {
    entityManager.flush();
    return jdbc.queryForObject(
        "SELECT count(*) FROM assets WHERE asset_name = ?", Integer.class, name);
  }

  private String[] markingsOf(String name) {
    entityManager.flush();
    return jdbc.queryForObject(
        "SELECT marking_ids FROM assets WHERE asset_name = ?",
        (rs, i) -> {
          java.sql.Array array = rs.getArray(1);
          return array == null ? new String[0] : (String[]) array.getArray();
        },
        name);
  }

  private int markingCount() {
    entityManager.flush();
    return jdbc.queryForObject(
        "SELECT count(*) FROM marking_definitions WHERE tenant_id = ?", Integer.class, tenantId);
  }

  private void setDevFeatures(String value) {
    openAEVConfig.setEnabledDevFeatures(value);
    Cache cache = cacheManager.getCache("global");
    if (cache != null) {
      cache.clear();
    }
  }
}
