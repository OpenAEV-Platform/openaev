package io.openaev.rest.payload;

import static io.openaev.rest.payload.PayloadApi.PAYLOAD_URI;
import static io.openaev.rest.payload.PayloadApi.TENANT_PAYLOAD_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.TagLinkJdbc.column;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.ParserMode;
import io.openaev.database.model.ParserType;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tenant;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.integration.ManagerFactory;
import io.openaev.integration.impl.injectors.openaev.OpenaevInjectorIntegrationFactory;
import io.openaev.rest.payload.contract_output_element.ContractOutputElementInput;
import io.openaev.rest.payload.form.DetectionRemediationInput;
import io.openaev.rest.payload.form.PayloadCreateInput;
import io.openaev.rest.payload.form.PayloadUpdateInput;
import io.openaev.rest.payload.form.PayloadUpsertInput;
import io.openaev.rest.payload.output_parser.OutputParserInput;
import io.openaev.rest.payload.regex_group.RegexGroupInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.PayloadInputFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.composers.SecurityPlatformComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * A payload write uses an id sent for an output parser, a contract output element, a regex group or
 * a detection remediation only when it names a current child of the payload being written, at the
 * same level. Any other id is ignored: a new row is created, and the rows of every other payload
 * are neither read, moved nor changed. The rule is about the parent, so it holds for an admin
 * caller, for a payload of another tenant and for a payload of the same tenant.
 *
 * <p>Rows are read through JDBC on the test connection, which the statement inspector does not
 * rewrite, so they are read as stored whatever the request scope.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("A payload write updates only the child rows of the payload written")
class PayloadChildRowOwnershipApiTest extends IntegrationTest {

  private static final String TENANT_HEADER = "X-Tenant-Ids";

  private static final String OTHER_RULE = "other-(.*)";
  private static final String OTHER_FIELD = "otherField";
  private static final String OTHER_INDEX = "$9";
  private static final String OTHER_TEXT = "other remediation text";
  private static final String OWN_RULE = "own-(.*)";
  private static final String OWN_FIELD = "ownField";
  private static final String OWN_INDEX = "$2";
  private static final String OWN_TEXT = "own remediation text";
  private static final String SUBMITTED_RULE = "submitted-(.*)";
  private static final String SUBMITTED_FIELD = "submittedField";
  private static final String SUBMITTED_INDEX = "$1";
  private static final String SUBMITTED_TEXT = "submitted remediation text";

  private static final String PARSERS_OF =
      "SELECT output_parser_id FROM output_parsers WHERE output_parser_payload_id = ?";
  private static final String PARSER_PAYLOAD =
      "SELECT output_parser_payload_id FROM output_parsers WHERE output_parser_id = ?";
  private static final String PARSER_MODE =
      "SELECT output_parser_mode FROM output_parsers WHERE output_parser_id = ?";
  private static final String PARSER_MODES_OF =
      "SELECT output_parser_mode || ':' || output_parser_id FROM output_parsers"
          + " WHERE output_parser_payload_id = ?";
  private static final String ELEMENTS_OF =
      "SELECT e.contract_output_element_id FROM contract_output_elements e"
          + " JOIN output_parsers p ON p.output_parser_id = e.contract_output_element_output_parser_id"
          + " WHERE p.output_parser_payload_id = ?";
  private static final String ELEMENT_PARSER =
      "SELECT contract_output_element_output_parser_id FROM contract_output_elements"
          + " WHERE contract_output_element_id = ?";
  private static final String ELEMENT_RULE =
      "SELECT contract_output_element_rule FROM contract_output_elements"
          + " WHERE contract_output_element_id = ?";
  private static final String ELEMENT_RULES_OF =
      "SELECT e.contract_output_element_rule || ':' || e.contract_output_element_id"
          + " FROM contract_output_elements e"
          + " JOIN output_parsers p ON p.output_parser_id = e.contract_output_element_output_parser_id"
          + " WHERE p.output_parser_payload_id = ?";
  private static final String GROUPS_OF =
      "SELECT g.regex_group_id FROM regex_groups g"
          + " JOIN contract_output_elements e"
          + " ON e.contract_output_element_id = g.regex_group_contract_output_element_id"
          + " JOIN output_parsers p ON p.output_parser_id = e.contract_output_element_output_parser_id"
          + " WHERE p.output_parser_payload_id = ?";
  private static final String GROUP_ELEMENT =
      "SELECT regex_group_contract_output_element_id FROM regex_groups WHERE regex_group_id = ?";
  private static final String GROUP_INDEX =
      "SELECT regex_group_index_values FROM regex_groups WHERE regex_group_id = ?";
  private static final String GROUP_INDEXES_OF =
      "SELECT g.regex_group_index_values || ':' || g.regex_group_id FROM regex_groups g"
          + " JOIN contract_output_elements e"
          + " ON e.contract_output_element_id = g.regex_group_contract_output_element_id"
          + " JOIN output_parsers p ON p.output_parser_id = e.contract_output_element_output_parser_id"
          + " WHERE p.output_parser_payload_id = ?";
  private static final String ELEMENTS_OF_PARSER =
      "SELECT contract_output_element_id FROM contract_output_elements"
          + " WHERE contract_output_element_output_parser_id = ?";
  private static final String GROUPS_OF_ELEMENT =
      "SELECT regex_group_id FROM regex_groups WHERE regex_group_contract_output_element_id = ?";
  private static final String ROW_COUNTS =
      "SELECT (SELECT count(*) FROM output_parsers) || ',' ||"
          + " (SELECT count(*) FROM contract_output_elements) || ',' ||"
          + " (SELECT count(*) FROM regex_groups) || ',' ||"
          + " (SELECT count(*) FROM detection_remediations) WHERE ?::text IS NOT NULL";
  private static final String REMEDIATIONS_OF =
      "SELECT detection_remediation_id FROM detection_remediations"
          + " WHERE detection_remediation_payload_id = ?";
  private static final String REMEDIATION_PAYLOAD =
      "SELECT detection_remediation_payload_id FROM detection_remediations"
          + " WHERE detection_remediation_id = ?";
  private static final String REMEDIATION_VALUES =
      "SELECT detection_remediation_values::text FROM detection_remediations"
          + " WHERE detection_remediation_id = ?";
  private static final String REMEDIATION_VALUES_OF =
      "SELECT detection_remediation_values::text || '#' || detection_remediation_id"
          + " FROM detection_remediations WHERE detection_remediation_payload_id = ?";

  /** Where the row sent by id lives. */
  enum Owner {
    OTHER_TENANT,
    SAME_TENANT
  }

  /** The level of the row sent by id. */
  enum Kind {
    PARSER,
    ELEMENT,
    GROUP,
    REMEDIATION
  }

  /** The route of the write. */
  enum Route {
    PREFIXED,
    NON_PREFIXED
  }

  /** A level-above case: where the id is found, relative to the parent it is sent under. */
  enum Nested {
    ELEMENT_OF_OTHER_OWN_PARSER,
    OWN_PARSER_SENT_TWICE,
    ELEMENT_OF_OTHER_TENANT_UNDER_OWN_PARSER,
    ELEMENT_OF_OTHER_PAYLOAD_UNDER_OWN_PARSER
  }

  /** A payload with two output parsers, each with one element holding one regex group. */
  record TwoParsers(
      String payload,
      String parserOne,
      String elementOne,
      String groupOne,
      String parserTwo,
      String elementTwo,
      String groupTwo) {}

  /** The rows of one payload, read from the database. */
  record Rows(String payload, String parser, String element, String group, String remediation) {}

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;
  @Autowired private ManagerFactory managerFactory;
  @Autowired private SecurityPlatformComposer securityPlatformComposer;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private String tenantA;
  private String tenantB;
  private String platformA;
  private String platformB;
  private Rows rowsOfWritten;
  private Rows rowsOfOtherInTenantA;
  private Rows rowsOfOtherInTenantB;

  static Stream<Arguments> ownerAndKindOnEveryRoute() {
    return Stream.of(Owner.values())
        .flatMap(
            owner ->
                Stream.of(Kind.values())
                    .flatMap(
                        kind ->
                            Stream.of(Route.values())
                                .map(route -> Arguments.of(owner, kind, route))));
  }

  static Stream<Arguments> ownerAndKind() {
    return Stream.of(Owner.values())
        .flatMap(owner -> Stream.of(Kind.values()).map(kind -> Arguments.of(owner, kind)));
  }

  /** A create has no current row to hang a lower level on, so it sends parsers and elements. */
  static Stream<Arguments> ownerAndTopKind() {
    return Stream.of(Owner.values())
        .flatMap(
            owner -> Stream.of(Kind.PARSER, Kind.ELEMENT).map(kind -> Arguments.of(owner, kind)));
  }

  static Stream<Arguments> ownerAndOutputKind() {
    return Stream.of(Owner.values())
        .flatMap(
            owner ->
                Stream.of(Kind.PARSER, Kind.ELEMENT, Kind.GROUP)
                    .map(kind -> Arguments.of(owner, kind)));
  }

  @BeforeEach
  void seedTwoTenants() throws Exception {
    when(enterpriseEditionService.isEnterpriseLicenseInactive(any())).thenReturn(false);
    // The caller belongs to both tenants.
    tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    builtinConnectorRegistration.register(
        openaevInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    managerFactory.getManager(Tenant.DEFAULT_TENANT_UUID).monitorIntegrations();
    tenantA = Tenant.DEFAULT_TENANT_UUID;
    tenantB = tenantHelper.createTenantWithCurrentUser("payload-child-rows-b").getId();
    platformA = savePlatform(tenantA);
    platformB = savePlatform(tenantB);

    rowsOfWritten =
        createPayload(tenantA, platformA, "written", OWN_RULE, OWN_FIELD, OWN_INDEX, OWN_TEXT);
    rowsOfOtherInTenantA =
        createPayload(
            tenantA, platformA, "other", OTHER_RULE, OTHER_FIELD, OTHER_INDEX, OTHER_TEXT);
    rowsOfOtherInTenantB =
        createPayload(
            tenantB, platformB, "other-b", OTHER_RULE, OTHER_FIELD, OTHER_INDEX, OTHER_TEXT);
    assertThat(
            column(
                entityManager,
                "SELECT tenant_id FROM payloads WHERE payload_id = ?",
                rowsOfOtherInTenantB.payload()))
        .containsExactly(tenantB);
    assertThat(
            column(
                entityManager,
                "SELECT tenant_id FROM payloads WHERE payload_id = ?",
                rowsOfOtherInTenantA.payload()))
        .containsExactly(tenantA);
  }

  // -- Update --

  @ParameterizedTest(name = "[{index}] a row of {0} sent by id at level {1}, route {2}")
  @MethodSource("ownerAndKindOnEveryRoute")
  @DisplayName(
      "given a row of another payload when an update sends its id then that row stays with its"
          + " payload and the payload written gets a new row")
  void given_updateSendingIdOfOtherRow_should_createNewRowAndLeaveTheOtherRow(
      Owner owner, Kind kind, Route route) throws Exception {
    // -- Arrange --
    Rows other = other(owner);
    assertOtherRowsStored(other);
    PayloadUpdateInput body = updateBody(kind, other, rowsOfWritten);

    // -- Act --
    mvc.perform(update(route, rowsOfWritten.payload(), body)).andExpect(status().isOk());

    // -- Assert --
    assertOtherRowUnchanged(kind, other);
    assertNewRowOfWritten(kind, other, rowsOfWritten.payload());
  }

  @Test
  @DisplayName(
      "given a payload with output parsers when an update sends the ids of its own rows then the"
          + " rows are updated in place")
  void given_updateSendingIdsOfOwnOutputRows_should_updateThemInPlace() throws Exception {
    // -- Arrange --
    PayloadUpdateInput body =
        ownRowsBody(rowsOfWritten.parser(), rowsOfWritten.element(), rowsOfWritten.group());

    // -- Act --
    mvc.perform(update(Route.PREFIXED, rowsOfWritten.payload(), body)).andExpect(status().isOk());

    // -- Assert --
    assertSoftly(
        soft -> {
          soft.assertThat(column(entityManager, PARSERS_OF, rowsOfWritten.payload()))
              .as("parser rows of the payload")
              .containsExactly(rowsOfWritten.parser());
          soft.assertThat(column(entityManager, PARSER_MODE, rowsOfWritten.parser()))
              .containsExactly(ParserMode.STDERR.name());
          soft.assertThat(column(entityManager, ELEMENTS_OF, rowsOfWritten.payload()))
              .as("element rows of the payload")
              .containsExactly(rowsOfWritten.element());
          soft.assertThat(column(entityManager, ELEMENT_RULE, rowsOfWritten.element()))
              .containsExactly(SUBMITTED_RULE);
          soft.assertThat(column(entityManager, GROUPS_OF, rowsOfWritten.payload()))
              .as("group rows of the payload")
              .containsExactly(rowsOfWritten.group());
          soft.assertThat(column(entityManager, GROUP_INDEX, rowsOfWritten.group()))
              .containsExactly(SUBMITTED_INDEX);
        });
  }

  @Test
  @DisplayName(
      "given a payload with a remediation when an update sends the id of its own remediation then"
          + " the remediation is updated in place")
  void given_updateSendingIdOfOwnRemediation_should_updateItInPlace() throws Exception {
    // -- Arrange --
    PayloadUpdateInput body = updateBody(Kind.REMEDIATION, rowsOfWritten, rowsOfWritten);

    // -- Act --
    mvc.perform(update(Route.PREFIXED, rowsOfWritten.payload(), body)).andExpect(status().isOk());

    // -- Assert --
    assertSoftly(
        soft -> {
          soft.assertThat(column(entityManager, REMEDIATIONS_OF, rowsOfWritten.payload()))
              .as("remediation rows of the payload")
              .containsExactly(rowsOfWritten.remediation());
          soft.assertThat(column(entityManager, REMEDIATION_VALUES, rowsOfWritten.remediation()))
              .singleElement()
              .asString()
              .contains(SUBMITTED_TEXT);
        });
  }

  // -- Create --

  @ParameterizedTest(name = "[{index}] a row of {0} sent by id at level {1}")
  @MethodSource("ownerAndTopKind")
  @DisplayName(
      "given a row of another payload when a create sends its id then that row stays with its"
          + " payload and the new payload gets a new row")
  void given_createSendingIdOfOtherRow_should_createNewRowAndLeaveTheOtherRow(
      Owner owner, Kind kind) throws Exception {
    // -- Arrange --
    Rows other = other(owner);
    assertOtherRowsStored(other);
    PayloadUpdateInput shape = updateBody(kind, other, null);
    PayloadCreateInput body =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of());
    body.setName("created-" + UUID.randomUUID());
    body.setOutputParsers(shape.getOutputParsers());

    // -- Act --
    String response =
        mvc.perform(
                post(TENANT_PAYLOAD_URI, tenantA)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(body))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // -- Assert --
    String created = JsonPath.read(response, "$.payload_id");
    assertOtherRowUnchanged(kind, other);
    assertNewRowOfWritten(kind, other, created);
  }

  // -- Upsert --

  @ParameterizedTest(name = "[{index}] a row of {0} sent by id at level {1}")
  @MethodSource("ownerAndOutputKind")
  @DisplayName(
      "given a row of another payload when an upsert of an existing payload sends its id then"
          + " that row stays with its payload and the payload written gets a new row")
  void given_upsertSendingIdOfOtherRow_should_createNewRowAndLeaveTheOtherRow(
      Owner owner, Kind kind) throws Exception {
    // -- Arrange --
    String externalId = "child-rows-" + UUID.randomUUID();
    upsert(externalId, initialBody());
    String written = payloadOfExternalId(externalId);
    Rows own = rowsOf(written);
    Rows other = other(owner);
    assertOtherRowsStored(other);

    // -- Act --
    upsert(externalId, updateBody(kind, other, own));

    // -- Assert --
    assertOtherRowUnchanged(kind, other);
    assertNewRowOfWritten(kind, other, written);
  }

  @Test
  @DisplayName(
      "given a payload created by an upsert when an upsert sends the ids of its own output rows"
          + " then the rows are updated in place")
  void given_upsertSendingIdsOfOwnRows_should_updateThemInPlace() throws Exception {
    // -- Arrange --
    String externalId = "child-rows-" + UUID.randomUUID();
    upsert(externalId, initialBody());
    String written = payloadOfExternalId(externalId);
    Rows own = rowsOf(written);
    PayloadUpdateInput second = ownRowsBody(own.parser(), own.element(), own.group());

    // -- Act --
    upsert(externalId, second);

    // -- Assert --
    assertSoftly(
        soft -> {
          soft.assertThat(column(entityManager, PARSERS_OF, written)).containsExactly(own.parser());
          soft.assertThat(column(entityManager, ELEMENTS_OF, written))
              .containsExactly(own.element());
          soft.assertThat(column(entityManager, GROUPS_OF, written)).containsExactly(own.group());
          soft.assertThat(column(entityManager, GROUP_INDEX, own.group()))
              .containsExactly(SUBMITTED_INDEX);
        });
  }

  // -- Nested ids: the level above the row sent by id --

  @ParameterizedTest(name = "[{index}] {0}")
  @EnumSource(Nested.class)
  @DisplayName(
      "given ids of rows under another parent when an update sends them under a parser of the"
          + " payload then no row of another parent moves and the payload gets new rows")
  void given_updateSendingNestedIdsOfOtherParent_should_notMoveAnyRow(Nested nested)
      throws Exception {
    // -- Arrange --
    TwoParsers written = createTwoParserPayload();
    List<String> beforeInA = snapshot(rowsOfOtherInTenantA);
    List<String> beforeInB = snapshot(rowsOfOtherInTenantB);
    Rows foreign =
        nested == Nested.ELEMENT_OF_OTHER_TENANT_UNDER_OWN_PARSER
            ? rowsOfOtherInTenantB
            : rowsOfOtherInTenantA;
    assertOtherRowsStored(foreign);
    PayloadUpdateInput body = PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of());
    body.setName("updated-" + UUID.randomUUID());
    body.setOutputParsers(nestedParsers(nested, written, foreign));

    // -- Act --
    mvc.perform(update(Route.PREFIXED, written.payload(), body)).andExpect(status().isOk());

    // -- Assert --
    assertThat(snapshot(rowsOfOtherInTenantA))
        .as("rows of the other payload in A")
        .isEqualTo(beforeInA);
    assertThat(snapshot(rowsOfOtherInTenantB))
        .as("rows of the other payload in B")
        .isEqualTo(beforeInB);
    switch (nested) {
      case ELEMENT_OF_OTHER_OWN_PARSER ->
          assertSoftly(
              soft -> {
                soft.assertThat(column(entityManager, ELEMENT_PARSER, written.elementTwo()))
                    .as("parser owning the element sent under another parser")
                    .containsExactly(written.parserTwo());
                soft.assertThat(column(entityManager, GROUP_ELEMENT, written.groupTwo()))
                    .as("element owning the group sent with it")
                    .containsExactly(written.elementTwo());
                soft.assertThat(column(entityManager, ELEMENTS_OF_PARSER, written.parserOne()))
                    .as("elements of the parser the id is sent under")
                    .hasSize(1)
                    .doesNotContain(written.elementTwo());
                soft.assertThat(column(entityManager, ELEMENTS_OF, written.payload()))
                    .as("element rows of the payload")
                    .hasSize(2);
              });
      case OWN_PARSER_SENT_TWICE ->
          assertSoftly(
              soft -> {
                soft.assertThat(column(entityManager, PARSER_PAYLOAD, written.parserOne()))
                    .as("payload owning the parser sent twice")
                    .containsExactly(written.payload());
                soft.assertThat(column(entityManager, PARSERS_OF, written.payload()))
                    .as("parser rows of the payload")
                    .hasSize(2)
                    .contains(written.parserOne());
                soft.assertThat(column(entityManager, ELEMENT_PARSER, written.elementOne()))
                    .as("parser owning the element sent under both inputs")
                    .containsExactly(written.parserOne());
                soft.assertThat(column(entityManager, ELEMENTS_OF, written.payload()))
                    .as("element rows of the payload")
                    .hasSize(2)
                    .contains(written.elementOne());
                soft.assertThat(column(entityManager, GROUP_ELEMENT, written.groupOne()))
                    .as("element owning the group sent under both inputs")
                    .containsExactly(written.elementOne());
                soft.assertThat(column(entityManager, GROUPS_OF, written.payload()))
                    .as("group rows of the payload")
                    .hasSize(2)
                    .contains(written.groupOne());
              });
      case ELEMENT_OF_OTHER_TENANT_UNDER_OWN_PARSER, ELEMENT_OF_OTHER_PAYLOAD_UNDER_OWN_PARSER ->
          assertSoftly(
              soft -> {
                assertOtherRowUnchanged(Kind.ELEMENT, foreign);
                assertOtherRowUnchanged(Kind.GROUP, foreign);
                soft.assertThat(column(entityManager, PARSERS_OF, written.payload()))
                    .as("parser rows of the payload")
                    .containsExactly(written.parserOne());
                soft.assertThat(column(entityManager, ELEMENTS_OF, written.payload()))
                    .as("element rows of the payload")
                    .singleElement()
                    .isNotEqualTo(foreign.element());
                soft.assertThat(column(entityManager, GROUPS_OF, written.payload()))
                    .as("group rows of the payload")
                    .singleElement()
                    .isNotEqualTo(foreign.group());
              });
    }
  }

  // -- Upsert: new payload, and the same ids sent twice --

  @ParameterizedTest(name = "[{index}] rows of a payload of {0} sent by id")
  @EnumSource(Owner.class)
  @DisplayName(
      "given rows of another payload when an upsert creates a new payload sending their ids then"
          + " those rows stay with their payload and the new payload gets new rows")
  void given_upsertOfNewPayloadSendingIdsOfOtherRows_should_createNewRowsAndLeaveTheOtherRows(
      Owner owner) throws Exception {
    // -- Arrange --
    Rows other = other(owner);
    assertOtherRowsStored(other);
    List<String> before = snapshot(other);
    String externalId = "child-rows-" + UUID.randomUUID();
    PayloadUpdateInput shape = PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of());
    shape.setOutputParsers(Set.of(parser(other.parser(), other.element(), other.group())));
    shape.setDetectionRemediations(
        List.of(remediation(other.remediation(), platformA, SUBMITTED_TEXT)));

    // -- Act --
    upsert(externalId, shape);

    // -- Assert --
    String written = payloadOfExternalId(externalId);
    assertThat(snapshot(other)).as("rows of the other payload").isEqualTo(before);
    for (Kind kind : Kind.values()) {
      assertOtherRowUnchanged(kind, other);
      assertNewRowOfWritten(kind, other, written);
    }
  }

  @Test
  @DisplayName(
      "given a payload upserted twice with the ids of its own output rows then the second sync"
          + " adds no row and the ids are stable")
  void given_upsertResendingOwnIdsTwice_should_notGrowTheRows() throws Exception {
    // -- Arrange --
    String externalId = "child-rows-" + UUID.randomUUID();
    upsert(externalId, initialBody());
    String written = payloadOfExternalId(externalId);
    Rows own = rowsOf(written);
    List<String> counts = column(entityManager, ROW_COUNTS, written);
    PayloadUpdateInput sync = ownRowsBody(own.parser(), own.element(), own.group());

    // -- Act --
    upsert(externalId, sync);
    List<String> countsAfterFirstSync = column(entityManager, ROW_COUNTS, written);
    upsert(externalId, sync);

    // -- Assert --
    assertSoftly(
        soft -> {
          soft.assertThat(countsAfterFirstSync)
              .as("row counts after the first sync")
              .isEqualTo(counts);
          soft.assertThat(column(entityManager, ROW_COUNTS, written))
              .as("row counts after the second sync")
              .isEqualTo(counts);
          soft.assertThat(rowsOf(written)).as("ids of the payload rows").isEqualTo(own);
          soft.assertThat(column(entityManager, GROUP_INDEX, own.group()))
              .containsExactly(SUBMITTED_INDEX);
        });
  }

  // -- Assertions --

  private void assertOtherRowsStored(Rows other) {
    assertSoftly(
        soft -> {
          soft.assertThat(column(entityManager, PARSER_PAYLOAD, other.parser()))
              .containsExactly(other.payload());
          soft.assertThat(column(entityManager, ELEMENT_PARSER, other.element()))
              .containsExactly(other.parser());
          soft.assertThat(column(entityManager, GROUP_ELEMENT, other.group()))
              .containsExactly(other.element());
          soft.assertThat(column(entityManager, REMEDIATION_PAYLOAD, other.remediation()))
              .containsExactly(other.payload());
        });
  }

  /** The row sent by id stays with its parent, with its stored values. */
  private void assertOtherRowUnchanged(Kind kind, Rows other) {
    switch (kind) {
      case PARSER ->
          assertSoftly(
              soft -> {
                soft.assertThat(column(entityManager, PARSER_PAYLOAD, other.parser()))
                    .as("payload owning the parser sent by id")
                    .containsExactly(other.payload());
                soft.assertThat(column(entityManager, PARSER_MODE, other.parser()))
                    .as("mode of the parser sent by id")
                    .containsExactly(ParserMode.READ_FILE.name());
              });
      case ELEMENT ->
          assertSoftly(
              soft -> {
                soft.assertThat(column(entityManager, ELEMENT_PARSER, other.element()))
                    .as("parser owning the element sent by id")
                    .containsExactly(other.parser());
                soft.assertThat(column(entityManager, ELEMENT_RULE, other.element()))
                    .as("rule of the element sent by id")
                    .containsExactly(OTHER_RULE);
              });
      case GROUP ->
          assertSoftly(
              soft -> {
                soft.assertThat(column(entityManager, GROUP_ELEMENT, other.group()))
                    .as("element owning the group sent by id")
                    .containsExactly(other.element());
                soft.assertThat(column(entityManager, GROUP_INDEX, other.group()))
                    .as("index values of the group sent by id")
                    .containsExactly(OTHER_INDEX);
              });
      case REMEDIATION ->
          assertSoftly(
              soft -> {
                soft.assertThat(column(entityManager, REMEDIATION_PAYLOAD, other.remediation()))
                    .as("payload owning the remediation sent by id")
                    .containsExactly(other.payload());
                soft.assertThat(column(entityManager, REMEDIATION_VALUES, other.remediation()))
                    .as("values of the remediation sent by id")
                    .singleElement()
                    .asString()
                    .contains(OTHER_TEXT);
              });
    }
  }

  /** The payload written holds one row with the submitted values, under an id of its own. */
  private void assertNewRowOfWritten(Kind kind, Rows other, String written) {
    switch (kind) {
      case PARSER ->
          assertThat(column(entityManager, PARSER_MODES_OF, written))
              .as("parsers of the payload written")
              .singleElement()
              .asString()
              .startsWith(ParserMode.STDERR.name() + ":")
              .doesNotContain(other.parser());
      case ELEMENT ->
          assertThat(column(entityManager, ELEMENT_RULES_OF, written))
              .as("elements of the payload written")
              .singleElement()
              .asString()
              .startsWith(SUBMITTED_RULE + ":")
              .doesNotContain(other.element());
      case GROUP ->
          assertThat(column(entityManager, GROUP_INDEXES_OF, written))
              .as("groups of the payload written")
              .singleElement()
              .asString()
              .startsWith(SUBMITTED_INDEX + ":")
              .doesNotContain(other.group());
      case REMEDIATION ->
          assertThat(column(entityManager, REMEDIATION_VALUES_OF, written))
              .as("remediations of the payload written")
              .singleElement()
              .asString()
              .contains(SUBMITTED_TEXT)
              .doesNotContain(other.remediation());
    }
  }

  /** The rows of a payload as stored, sorted, with their ids. */
  private List<String> snapshot(Rows rows) {
    return Stream.of(
            column(entityManager, PARSER_MODES_OF, rows.payload()),
            column(entityManager, ELEMENT_RULES_OF, rows.payload()),
            column(entityManager, GROUP_INDEXES_OF, rows.payload()),
            column(entityManager, REMEDIATION_VALUES_OF, rows.payload()))
        .flatMap(List::stream)
        .sorted()
        .toList();
  }

  private Set<OutputParserInput> nestedParsers(Nested nested, TwoParsers written, Rows foreign) {
    return switch (nested) {
      case ELEMENT_OF_OTHER_OWN_PARSER ->
          Set.of(
              parserWith(
                  written.parserOne(),
                  written.elementTwo(),
                  null,
                  ParserMode.STDOUT,
                  "sentOneKey",
                  "one-(.*)"),
              parserWith(
                  written.parserTwo(),
                  written.elementTwo(),
                  written.groupTwo(),
                  ParserMode.STDERR,
                  "sentTwoKey",
                  "two-(.*)"));
      case OWN_PARSER_SENT_TWICE ->
          Set.of(
              parserWith(
                  written.parserOne(),
                  written.elementOne(),
                  written.groupOne(),
                  ParserMode.STDOUT,
                  "sentOneKey",
                  "one-(.*)"),
              parserWith(
                  written.parserOne(),
                  written.elementOne(),
                  written.groupOne(),
                  ParserMode.STDERR,
                  "sentTwoKey",
                  "two-(.*)"));
      case ELEMENT_OF_OTHER_TENANT_UNDER_OWN_PARSER, ELEMENT_OF_OTHER_PAYLOAD_UNDER_OWN_PARSER ->
          Set.of(
              parserWith(
                  written.parserOne(),
                  foreign.element(),
                  foreign.group(),
                  ParserMode.STDOUT,
                  "sentOneKey",
                  "one-(.*)"));
    };
  }

  private TwoParsers createTwoParserPayload() throws Exception {
    PayloadCreateInput input =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of());
    input.setName("two-parsers-" + UUID.randomUUID());
    input.setOutputParsers(
        Set.of(
            parserWith(null, null, null, ParserMode.STDOUT, "oneKey", "one-(.*)"),
            parserWith(null, null, null, ParserMode.STDERR, "twoKey", "two-(.*)")));
    String response =
        mvc.perform(
                post(TENANT_PAYLOAD_URI, tenantA)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(input))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String payload = JsonPath.read(response, "$.payload_id");
    List<String> parsers = column(entityManager, PARSERS_OF, payload);
    assertThat(parsers).hasSize(2);
    String elementOne = only(column(entityManager, ELEMENTS_OF_PARSER, parsers.get(0)));
    String elementTwo = only(column(entityManager, ELEMENTS_OF_PARSER, parsers.get(1)));
    return new TwoParsers(
        payload,
        parsers.get(0),
        elementOne,
        only(column(entityManager, GROUPS_OF_ELEMENT, elementOne)),
        parsers.get(1),
        elementTwo,
        only(column(entityManager, GROUPS_OF_ELEMENT, elementTwo)));
  }

  // -- Bodies --

  /** A body whose only id is the one of {@code other} at the given level. */
  private PayloadUpdateInput updateBody(Kind kind, Rows other, Rows own) {
    PayloadUpdateInput body = PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of());
    body.setName("updated-" + UUID.randomUUID());
    // The levels above the row sent by id are the own rows of the payload written, when it has any.
    switch (kind) {
      case PARSER -> body.setOutputParsers(Set.of(parser(other.parser(), null, null)));
      case ELEMENT ->
          body.setOutputParsers(
              Set.of(parser(own == null ? null : own.parser(), other.element(), null)));
      case GROUP ->
          body.setOutputParsers(Set.of(parser(own.parser(), own.element(), other.group())));
      case REMEDIATION ->
          body.setDetectionRemediations(
              List.of(remediation(other.remediation(), platformA, SUBMITTED_TEXT)));
    }
    return body;
  }

  /** The output parsers a payload starts with, under keys the later bodies do not use. */
  private PayloadUpdateInput initialBody() {
    PayloadUpdateInput body = ownRowsBody(null, null, null);
    body.getOutputParsers()
        .forEach(
            parser ->
                parser
                    .getContractOutputElements()
                    .forEach(element -> element.setKey("initialKey")));
    return body;
  }

  private PayloadUpdateInput ownRowsBody(String parser, String element, String group) {
    PayloadUpdateInput body = PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of());
    body.setName("updated-" + UUID.randomUUID());
    body.setOutputParsers(Set.of(parser(parser, element, group)));
    return body;
  }

  private OutputParserInput parser(String parserId, String elementId, String groupId) {
    return parserWith(
        parserId, elementId, groupId, ParserMode.STDERR, "submittedKey", SUBMITTED_RULE);
  }

  private OutputParserInput parserWith(
      String parserId, String elementId, String groupId, ParserMode mode, String key, String rule) {
    RegexGroupInput group = new RegexGroupInput();
    group.setId(groupId);
    group.setField(SUBMITTED_FIELD);
    group.setIndexValues(SUBMITTED_INDEX);
    ContractOutputElementInput element = new ContractOutputElementInput();
    element.setId(elementId);
    element.setFinding(true);
    element.setRule(rule);
    element.setName("submittedName");
    element.setKey(key);
    element.setType(ContractOutputType.Text);
    element.setRegexGroups(Set.of(group));
    OutputParserInput parser = new OutputParserInput();
    parser.setId(parserId);
    parser.setMode(mode);
    parser.setType(ParserType.REGEX);
    parser.setContractOutputElements(Set.of(element));
    return parser;
  }

  private DetectionRemediationInput remediation(String id, String platform, String text) {
    DetectionRemediationInput remediation = new DetectionRemediationInput();
    remediation.setId(id);
    remediation.setSecurityPlatformId(platform);
    remediation.setValues(text);
    return remediation;
  }

  // -- Requests and fixtures --

  private Rows other(Owner owner) {
    return owner == Owner.OTHER_TENANT ? rowsOfOtherInTenantB : rowsOfOtherInTenantA;
  }

  private MockHttpServletRequestBuilder update(Route route, String payload, PayloadUpdateInput body)
      throws Exception {
    MockHttpServletRequestBuilder request =
        route == Route.PREFIXED
            ? put(TENANT_PAYLOAD_URI + "/" + payload, tenantA)
            : put(PAYLOAD_URI + "/" + payload).header(TENANT_HEADER, tenantA);
    return request.contentType(MediaType.APPLICATION_JSON).content(asJsonString(body)).with(csrf());
  }

  private void upsert(String externalId, PayloadUpdateInput shape) throws Exception {
    PayloadUpsertInput body = PayloadInputFixture.getDefaultCommandPayloadUpsertInput(Set.of());
    body.setName("upserted-" + externalId);
    body.setExternalId(externalId);
    body.setOutputParsers(shape.getOutputParsers());
    body.setDetectionRemediations(shape.getDetectionRemediations());
    mvc.perform(
            post(TENANT_PAYLOAD_URI + "/upsert", tenantA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(body))
                .with(csrf()))
        .andExpect(status().isOk());
  }

  private String payloadOfExternalId(String externalId) {
    List<String> ids =
        column(
            entityManager,
            "SELECT p.payload_id FROM payloads p JOIN payload_identities i"
                + " ON i.payload_identity_id = p.payload_identity"
                + " WHERE i.payload_external_id = ?",
            externalId);
    assertThat(ids).hasSize(1);
    return ids.get(0);
  }

  private Rows createPayload(
      String tenant,
      String platform,
      String name,
      String rule,
      String field,
      String index,
      String text)
      throws Exception {
    RegexGroupInput group = new RegexGroupInput();
    group.setField(field);
    group.setIndexValues(index);
    ContractOutputElementInput element = new ContractOutputElementInput();
    element.setFinding(true);
    element.setRule(rule);
    element.setName(name + "Name");
    element.setKey(name + "Key");
    element.setType(ContractOutputType.Text);
    element.setRegexGroups(Set.of(group));
    OutputParserInput parser = new OutputParserInput();
    parser.setMode(rule.equals(OWN_RULE) ? ParserMode.STDOUT : ParserMode.READ_FILE);
    parser.setType(ParserType.REGEX);
    parser.setContractOutputElements(Set.of(element));

    PayloadCreateInput input =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of());
    input.setName(name + "-" + UUID.randomUUID());
    input.setOutputParsers(Set.of(parser));
    input.setDetectionRemediations(List.of(remediation(null, platform, text)));
    String response =
        mvc.perform(
                post(TENANT_PAYLOAD_URI, tenant)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(input))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return rowsOf(JsonPath.read(response, "$.payload_id"));
  }

  private Rows rowsOf(String payload) {
    return new Rows(
        payload,
        only(column(entityManager, PARSERS_OF, payload)),
        only(column(entityManager, ELEMENTS_OF, payload)),
        only(column(entityManager, GROUPS_OF, payload)),
        column(entityManager, REMEDIATIONS_OF, payload).stream().findFirst().orElse(null));
  }

  private static String only(List<String> values) {
    assertThat(values).hasSize(1);
    return values.get(0);
  }

  private String savePlatform(String tenant) {
    SecurityPlatform platform =
        SecurityPlatformFixture.createDefault("Platform " + UUID.randomUUID(), "EDR");
    platform.setTenant(new Tenant(tenant));
    return securityPlatformComposer.forSecurityPlatform(platform).persist().get().getId();
  }
}
