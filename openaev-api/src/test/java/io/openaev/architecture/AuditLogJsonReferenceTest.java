package io.openaev.architecture;

import static io.openaev.rest.role.TenantRoleApi.ROLE_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.aop.audit_log.AuditLogTestHelper;
import io.openaev.aop.audit_log.AuditLogger;
import io.openaev.database.model.Capability;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.role.form.RoleInput;
import io.openaev.service.PlatformSettingsService;
import io.openaev.utils.mockUser.WithMockUser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pins the JSON of the audit log, which external tools read: the event an entity change writes,
 * with the snapshots and the field diff {@code ModelBaseListener} builds.
 *
 * <p>Array order is compared, except in the capability arrays of a role and of its field diff,
 * which are sorted first: the capabilities are a set. Only the file transport is captured: the
 * console transport serializes the same event with the same mapper and pretty printer, and only
 * adds a prefix.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@TestPropertySource(
    properties = {
      "openaev.audit-logs.transports=file",
      "openaev.audit-logs.halt-on-failure=false",
      "AUDIT_LOG_DIR=target/test-audit-log-reference"
    })
@DisplayName("Audit log events keep their reference JSON")
class AuditLogJsonReferenceTest extends IntegrationTest {

  private static final Path AUDIT_LOG_FILE = Path.of("target/test-audit-log-reference/audit.log");
  private static final String APPENDER_NAME = "AUDIT_LOG_REFERENCE_APPENDER";
  private static final String EVENT_PREFIX = "[AUDIT] ";
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String ROLE_NAME = "reference-audit-role";
  private static final String ROLE_DESCRIPTION = "role of the audit log reference";

  @Autowired private MockMvc mvc;
  @Autowired private AuditLogger auditLogger;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;
  @MockitoBean private PlatformSettingsService platformSettingsService;

  @BeforeAll
  void setUpAuditFileAppender() throws Exception {
    AuditLogTestHelper.setupFileAppender(AUDIT_LOG_FILE, APPENDER_NAME);
  }

  @AfterAll
  void tearDownAuditFileAppender() {
    AuditLogTestHelper.teardownFileAppender(APPENDER_NAME);
  }

  @BeforeEach
  void enableAuditLogger() {
    Mockito.when(enterpriseEditionService.isLicenseActive(Mockito.any())).thenReturn(true);
    assertThat(auditLogger.isAuditLoggingEnabled()).isTrue();
  }

  @Nested
  @DisplayName("Entity change")
  class EntityChange {

    @Test
    @Tag("rfc_oaev_0002_tst_004")
    @WithMockUser(
        autoJoinDefaultTenant = true,
        withCapabilities = {
          Capability.MANAGE_TENANT_USERS_GROUPS_AND_ROLES,
          Capability.MANAGE_ASSESSMENT,
          Capability.MANAGE_ASSETS
        })
    @DisplayName(
        "given a role created then updated, when audited, then both events match the reference")
    void given_a_role_created_then_updated_should_write_the_reference_audit_events()
        throws Exception {
      // Arrange
      long sizeBeforeCreate = Files.size(AUDIT_LOG_FILE);

      // Act
      String roleId = createRole();
      // Events are written asynchronously: wait for this one before measuring the next.
      String createEvents = newEvents(sizeBeforeCreate, "\"event_scope\" : \"create\"");
      // A fresh load gives ModelBaseListener the snapshot the update diff is computed from.
      entityManager.flush();
      entityManager.clear();
      long sizeBeforeUpdate = Files.size(AUDIT_LOG_FILE);
      mvc.perform(
              put(ROLE_URI + "/" + roleId)
                  .content(
                      asJsonString(
                          new RoleInput(
                              ROLE_NAME, ROLE_DESCRIPTION, Set.of(Capability.MANAGE_ASSETS))))
                  .contentType(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());
      String updateEvents = newEvents(sizeBeforeUpdate, "\"event_scope\" : \"update\"");

      // Assert
      assertSameEvents("audit/role-create.json", createEvents);
      assertSameEvents("audit/role-update.json", updateEvents);
    }
  }

  private static String newEvents(long sizeBefore, String expectedSnippet) {
    return AuditLogTestHelper.assertAuditLogContainsNewContent(
        AUDIT_LOG_FILE, sizeBefore, expectedSnippet);
  }

  private static void assertSameEvents(String path, String events) throws Exception {
    JsonReferenceFiles.assertSameJson(
        path, JsonReferenceFiles.withoutVolatileValues(withSortedCapabilities(asArray(events))));
  }

  // Capabilities are a set: the audit log writes them in no fixed order.
  private static String withSortedCapabilities(String events) throws Exception {
    JsonNode tree = MAPPER.readTree(events);
    for (JsonNode capabilities : tree.findValues("role_capabilities")) {
      sort(capabilities);
    }
    for (JsonNode change : tree.findValues("changes")) {
      for (JsonNode fieldChange : change) {
        if ("capabilities".equals(fieldChange.path("field").asText())) {
          sort(fieldChange.get("old_value"));
          sort(fieldChange.get("new_value"));
        }
      }
    }
    return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(tree);
  }

  private static void sort(JsonNode node) {
    if (node instanceof ArrayNode array) {
      List<JsonNode> sorted = new ArrayList<>();
      array.forEach(sorted::add);
      sorted.sort(Comparator.comparing(JsonNode::asText));
      array.removeAll();
      array.addAll(sorted);
    }
  }

  private String createRole() throws Exception {
    String response =
        mvc.perform(
                post(ROLE_URI)
                    .content(
                        asJsonString(
                            new RoleInput(
                                ROLE_NAME, ROLE_DESCRIPTION, Set.of(Capability.ACCESS_ASSESSMENT))))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.role_id");
  }

  /** The log holds one indented JSON document per event, each prefixed by the transport. */
  private static String asArray(String events) {
    String documents = events.strip().replace(EVENT_PREFIX, "");
    return "[" + documents.replaceAll("}\\s*\\n\\{", "},\n{") + "]";
  }
}
