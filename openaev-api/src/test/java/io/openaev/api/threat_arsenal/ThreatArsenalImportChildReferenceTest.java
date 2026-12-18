package io.openaev.api.threat_arsenal;

import static io.openaev.api.threat_arsenal.ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL;
import static io.openaev.api.threat_arsenal.ThreatArsenalApi.THREAT_ARSENAL_URL;
import static io.openaev.config.TxCtxArgumentResolver.TENANT_IDS_HEADER;
import static io.openaev.jsonapi.GenericJsonApiIUtils.resolveType;
import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Command;
import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.OutputParser;
import io.openaev.database.model.Payload;
import io.openaev.database.model.RegexGroup;
import io.openaev.database.model.Tenant;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.jsonapi.JsonApiDocument;
import io.openaev.jsonapi.Relationship;
import io.openaev.jsonapi.ResourceIdentifier;
import io.openaev.jsonapi.ResourceObject;
import io.openaev.rest.payload.form.PayloadCreateInput;
import io.openaev.service.ZipJsonService;
import io.openaev.utils.fixtures.PayloadInputFixture;
import io.openaev.utils.helpers.PayloadChildRowTestHelper;
import io.openaev.utils.helpers.PayloadChildRowTestHelper.Kind;
import io.openaev.utils.helpers.PayloadChildRowTestHelper.Row;
import io.openaev.utils.helpers.PayloadChildRowTestHelper.Rows;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * A payload bundle binds a child row (output parser, contract output element, regex group,
 * detection remediation) only when it includes that row. A child the bundle names by id without
 * including it is left out, as the payload write routes ignore the id of a row of another payload:
 * every row of another payload stays with its payload, and the answer names none of them.
 *
 * <p>Rows are read back through the repositories, in the scope of the tenant that owns them, after
 * the session is emptied.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("A payload bundle import binds only the child rows the bundle includes")
class ThreatArsenalImportChildReferenceTest extends IntegrationTest {

  private static final String CASES =
      "io.openaev.api.threat_arsenal.ThreatArsenalImportChildReferenceTest#everyCase";
  private static final String INCLUDED_CASES =
      "io.openaev.api.threat_arsenal.ThreatArsenalImportChildReferenceTest#includedCases";

  enum Route {
    TENANT_IN_PATH,
    TENANT_IN_HEADER
  }

  enum Owner {
    SAME_TENANT,
    OTHER_TENANT
  }

  /**
   * How a bundle names a child level: the relationship from its parent, its resource type, and the
   * attributes of a bundle row of it, whose {@code value} differs from the stored rows.
   */
  private record BundleLevel(
      String relation, String type, String value, Map<String, Object> attributes) {

    static BundleLevel of(Kind kind) {
      return switch (kind) {
        case PARSER ->
            new BundleLevel(
                "payload_output_parsers",
                resolveType(OutputParser.class),
                "STDERR",
                Map.of("output_parser_mode", "STDERR", "output_parser_type", "REGEX"));
        case ELEMENT ->
            new BundleLevel(
                "output_parser_contract_output_elements",
                resolveType(ContractOutputElement.class),
                "bundle-(.*)",
                Map.of(
                    "contract_output_element_rule", "bundle-(.*)",
                    "contract_output_element_key", "bundleKey",
                    "contract_output_element_name", "bundleName",
                    "contract_output_element_type", "text",
                    "contract_output_element_is_finding", true));
        case GROUP ->
            new BundleLevel(
                "contract_output_element_regex_groups",
                resolveType(RegexGroup.class),
                "$7",
                Map.of("regex_group_field", "bundleField", "regex_group_index_values", "$7"));
        case REMEDIATION ->
            new BundleLevel(
                "payload_detection_remediations",
                resolveType(DetectionRemediation.class),
                null,
                Map.of());
      };
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private PayloadChildRowTestHelper childRows;
  @Autowired private ZipJsonService<Payload> zipJsonService;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private String tenantA;
  private Rows rowsInTenantA;
  private Rows rowsInTenantB;

  static Stream<Arguments> everyCase() {
    return cases(Kind.values());
  }

  /** The levels a bundle imports as new rows: an included remediation has no import path yet. */
  static Stream<Arguments> includedCases() {
    return cases(Kind.PARSER, Kind.ELEMENT, Kind.GROUP);
  }

  private static Stream<Arguments> cases(Kind... kinds) {
    return Stream.of(Route.values())
        .flatMap(
            route ->
                Stream.of(Owner.values())
                    .flatMap(owner -> Stream.of(kinds).map(k -> Arguments.of(route, owner, k))));
  }

  @BeforeEach
  void seedTwoTenants() throws Exception {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    // The caller belongs to both tenants and imports into tenant A.
    tenantA = Tenant.DEFAULT_TENANT_UUID;
    String tenantB = childRows.seedTwoTenants("bundle-child-rows-b");
    rowsInTenantA = createPayload(tenantA);
    rowsInTenantB = createPayload(tenantB);
  }

  @Nested
  @DisplayName("A child the bundle names by id without including it")
  class NotIncluded {

    @ParameterizedTest(name = "[{index}] {0}, a row of {1} at level {2}")
    @MethodSource(CASES)
    @DisplayName(
        "given a bundle naming a child row it does not include when it is imported then the row"
            + " stays with its payload and the answer names no row of that payload")
    void given_childNamedButNotIncluded_should_leaveTheRowWithItsPayload(
        Route route, Owner owner, Kind kind) throws Exception {
      // Arrange
      Rows other = owner == Owner.OTHER_TENANT ? rowsInTenantB : rowsInTenantA;
      assertThat(parents(kind, other)).containsExactly(other.parentOf(kind));
      byte[] bundle = bundle(kind, other.idOf(kind), false);

      // Act
      MockHttpServletResponse response = importBundle(route, bundle).andReturn().getResponse();
      endAsTheTransactionWould(response);

      // Assert
      String body = response.getContentAsString();
      assertSoftly(
          soft -> {
            soft.assertThat(response.getStatus()).as("import status").isEqualTo(200);
            soft.assertThat(body)
                .as("answer of the import")
                .doesNotContain(other.payload())
                .doesNotContain(other.parentOf(kind))
                .doesNotContain(other.idOf(kind));
            soft.assertThat(parents(kind, other))
                .as("parent of the row named by id")
                .containsExactly(other.parentOf(kind));
          });
    }
  }

  @Nested
  @DisplayName("A child the bundle includes")
  class Included {

    @ParameterizedTest(name = "[{index}] {0}, the id of a row of {1} at level {2}")
    @MethodSource(INCLUDED_CASES)
    @DisplayName(
        "given a bundle including a child row under the id of a stored row when it is imported"
            + " then the payload gets a new row and the stored row stays with its payload")
    void given_childIncluded_should_importItAsANewRow(Route route, Owner owner, Kind kind)
        throws Exception {
      // Arrange
      Rows other = owner == Owner.OTHER_TENANT ? rowsInTenantB : rowsInTenantA;
      byte[] bundle = bundle(kind, other.idOf(kind), true);

      // Act
      String body =
          importBundle(route, bundle)
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      List<Row> imported =
          childRows.storedOf(kind, tenantA, JsonPath.read(body, "$.action_payload.payload_id"));
      assertSoftly(
          soft -> {
            soft.assertThat(imported).as("rows of the imported payload").hasSize(1);
            soft.assertThat(imported)
                .allSatisfy(row -> assertThat(row.id()).isNotEqualTo(other.idOf(kind)))
                .allSatisfy(row -> assertThat(row.value()).isEqualTo(BundleLevel.of(kind).value()));
            soft.assertThat(parents(kind, other))
                .as("parent of the stored row")
                .containsExactly(other.parentOf(kind));
          });
    }
  }

  // -- Bundles and requests --

  /**
   * A command bundle whose child at {@code kind} is named by {@code childId}, under new rows for
   * the levels above it. The child itself is in {@code included} only when {@code withChild} is
   * set.
   */
  private byte[] bundle(Kind kind, String childId, boolean withChild) throws Exception {
    List<Object> included = new ArrayList<>();
    if (withChild) {
      BundleLevel child = BundleLevel.of(kind);
      included.add(new ResourceObject(childId, child.type(), child.attributes(), null));
    }
    Kind level = kind;
    String child = childId;
    while (level == Kind.ELEMENT || level == Kind.GROUP) {
      Kind parentKind = level == Kind.GROUP ? Kind.ELEMENT : Kind.PARSER;
      BundleLevel parentLevel = BundleLevel.of(parentKind);
      String parent = UUID.randomUUID().toString();
      included.add(
          new ResourceObject(
              parent,
              parentLevel.type(),
              parentLevel.attributes(),
              Map.of(BundleLevel.of(level).relation(), named(level, child))));
      level = parentKind;
      child = parent;
    }
    Map<String, Object> attributes =
        Map.of(
            "payload_type", "Command",
            "payload_name", "bundle-" + UUID.randomUUID(),
            "command_executor", "bash",
            "command_content", "echo bundle",
            "payload_platforms", new String[] {"Linux"},
            "payload_source", "MANUAL",
            "payload_status", "VERIFIED",
            "payload_execution_arch", "ALL_ARCHITECTURES");
    ResourceObject root =
        new ResourceObject(
            null,
            resolveType(Command.class),
            attributes,
            Map.of(BundleLevel.of(level).relation(), named(level, child)));
    return zipJsonService.writeZip(new JsonApiDocument<>(root, included), emptyMap());
  }

  private static Relationship named(Kind kind, String id) {
    return new Relationship(List.of(new ResourceIdentifier(id, BundleLevel.of(kind).type())));
  }

  /** Sends the import on an empty session, as a new request starts. */
  private ResultActions importBundle(Route route, byte[] bundle) throws Exception {
    entityManager.flush();
    entityManager.clear();
    MockMultipartFile file = new MockMultipartFile("file", "bundle.zip", "application/zip", bundle);
    MockMultipartHttpServletRequestBuilder request =
        route == Route.TENANT_IN_PATH
            ? multipart(TENANT_THREAT_ARSENAL_URL + "/import", tenantA)
            : multipart(THREAT_ARSENAL_URL + "/import");
    if (route == Route.TENANT_IN_HEADER) {
      request.header(TENANT_IDS_HEADER, tenantA);
    }
    return mvc.perform(request.file(file).with(csrf()));
  }

  /**
   * The test transaction outlives the request: what an answered request left in the session is
   * written, as its commit would, and what a refused request left is dropped, as its rollback
   * would.
   */
  private void endAsTheTransactionWould(MockHttpServletResponse response) {
    if (response.getStatus() < 300) {
      entityManager.flush();
    }
    entityManager.clear();
  }

  // -- Reads and fixtures --

  /** The parent of the row of {@code rows} at {@code kind}: empty when the row is not stored. */
  private List<String> parents(Kind kind, Rows rows) {
    return childRows.parents(kind, rows.tenant(), rows.idOf(kind));
  }

  /** A payload created through the payload route, with one row at each child level. */
  private Rows createPayload(String tenant) throws Exception {
    PayloadCreateInput input =
        PayloadInputFixture.createDefaultPayloadCreateInputWithOutputParser(List.of());
    input.setName("stored-" + UUID.randomUUID());
    input.setDetectionRemediations(
        PayloadInputFixture.buildDetectionRemediations(List.of(childRows.savePlatform(tenant))));
    return childRows.rowsOf(tenant, childRows.create(mvc, tenant, input));
  }
}
