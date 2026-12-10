package io.openaev.rest.payload;

import static io.openaev.rest.payload.PayloadApi.TENANT_PAYLOAD_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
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
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.ContractOutputElement;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.OutputParser;
import io.openaev.database.model.ParserMode;
import io.openaev.database.model.Payload;
import io.openaev.database.model.RegexGroup;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ContractOutputElementRepository;
import io.openaev.database.repository.DetectionRemediationRepository;
import io.openaev.database.repository.OutputParserRepository;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.database.repository.RegexGroupRepository;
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
import io.openaev.utils.fixtures.DetectionRemediationFixture;
import io.openaev.utils.fixtures.PayloadInputFixture;
import io.openaev.utils.fixtures.SecurityPlatformFixture;
import io.openaev.utils.fixtures.composers.SecurityPlatformComposer;
import io.openaev.utils.fixtures.payload_fixture.ContractOutputElementInputFixture;
import io.openaev.utils.fixtures.payload_fixture.OutputParserInputFixture;
import io.openaev.utils.fixtures.payload_fixture.RegexGroupInputFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assertj.core.api.AbstractStringAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
 * same level, and only once. Any other id is ignored: a new row is created, and the rows of every
 * other payload are neither read, moved nor changed. The rule is about the parent, so it holds for
 * an admin caller, for a payload of another tenant and for a payload of the same tenant.
 *
 * <p>Both routes of a write (with the tenant in the path, and with the tenant in a header) map to
 * one handler method of {@code PayloadApi}, so the rule is tested on the route with the tenant in
 * the path.
 *
 * <p>Rows are read back through the repositories. Every read empties the session first, so it
 * answers from the database and not from an instance already loaded, and it runs in the scope of
 * the tenant that owns the rows.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("A payload write updates only the child rows of the payload written")
class PayloadChildRowOwnershipApiTest extends IntegrationTest {

  private static final String OTHER_RULE = "other-(.*)";
  private static final String OTHER_INDEX = "$9";
  private static final String OTHER_TEXT = "other remediation text";
  private static final String SUBMITTED_RULE = "submitted-(.*)";
  private static final String SUBMITTED_FIELD = "submittedField";
  private static final String SUBMITTED_INDEX = "$1";
  private static final String SUBMITTED_TEXT = "submitted remediation text";

  /** What a payload is created with: a parser mode, an element rule, a group and a remediation. */
  record Seed(ParserMode mode, String rule, String field, String index, String text) {}

  private static final Seed WRITTEN =
      new Seed(ParserMode.STDOUT, "own-(.*)", "ownField", "$2", "own remediation text");
  private static final Seed OTHER =
      new Seed(ParserMode.READ_FILE, OTHER_RULE, "otherField", OTHER_INDEX, OTHER_TEXT);

  /** The value each level stores for the rows of the other payload. */
  private static final Map<Kind, String> OTHER_VALUES =
      Map.of(
          Kind.PARSER, ParserMode.READ_FILE.name(),
          Kind.ELEMENT, OTHER_RULE,
          Kind.GROUP, OTHER_INDEX,
          Kind.REMEDIATION, OTHER_TEXT);

  /** The value each level stores for the row submitted by the write. */
  private static final Map<Kind, String> SUBMITTED_VALUES =
      Map.of(
          Kind.PARSER, ParserMode.STDERR.name(),
          Kind.ELEMENT, SUBMITTED_RULE,
          Kind.GROUP, SUBMITTED_INDEX,
          Kind.REMEDIATION, SUBMITTED_TEXT);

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

  /** A payload with two output parsers, each with one element holding one regex group. */
  record TwoParsers(
      String payload,
      String parserOne,
      String elementOne,
      String groupOne,
      String parserTwo,
      String elementTwo,
      String groupTwo) {}

  /** The rows of one payload, read from the database, with the tenant that owns them. */
  record Rows(
      String tenant,
      String payload,
      String parser,
      String element,
      String group,
      String remediation) {

    String idOf(Kind kind) {
      return switch (kind) {
        case PARSER -> parser;
        case ELEMENT -> element;
        case GROUP -> group;
        case REMEDIATION -> remediation;
      };
    }

    String parentOf(Kind kind) {
      return switch (kind) {
        case PARSER, REMEDIATION -> payload;
        case ELEMENT -> parser;
        case GROUP -> element;
      };
    }
  }

  /** A stored row: its id, the id of its parent and one stored value. */
  record Row(String id, String parent, String value) {
    String key() {
      return value + ":" + id;
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;
  @Autowired private ManagerFactory managerFactory;
  @Autowired private SecurityPlatformComposer securityPlatformComposer;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private PayloadRepository payloadRepository;
  @Autowired private OutputParserRepository outputParserRepository;
  @Autowired private ContractOutputElementRepository contractOutputElementRepository;
  @Autowired private RegexGroupRepository regexGroupRepository;
  @Autowired private DetectionRemediationRepository detectionRemediationRepository;

  @MockitoBean private EnterpriseEditionService enterpriseEditionService;

  private String tenantA;
  private String tenantB;
  private String platformA;
  private String platformB;
  private Rows rowsOfWritten;
  private Rows rowsOfOtherInTenantA;
  private Rows rowsOfOtherInTenantB;

  private static Stream<Arguments> ownersAnd(Kind... kinds) {
    return Stream.of(Owner.values())
        .flatMap(owner -> Stream.of(kinds).map(kind -> Arguments.of(owner, kind)));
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

    rowsOfWritten = createPayload(tenantA, platformA, "written", WRITTEN);
    rowsOfOtherInTenantA = createPayload(tenantA, platformA, "other", OTHER);
    rowsOfOtherInTenantB = createPayload(tenantB, platformB, "other-b", OTHER);
    assertThat(tenantOfPayload(tenantB, rowsOfOtherInTenantB.payload())).containsExactly(tenantB);
    assertThat(tenantOfPayload(tenantA, rowsOfOtherInTenantA.payload())).containsExactly(tenantA);
  }

  @Nested
  @DisplayName("An update of an existing payload")
  class Updates {

    static Stream<Arguments> everyLevel() {
      return ownersAnd(Kind.values());
    }

    @ParameterizedTest(name = "[{index}] a row of {0} sent by id at level {1}")
    @MethodSource("everyLevel")
    @DisplayName(
        "given a row of another payload when an update sends its id then that row stays with its"
            + " payload and the payload written gets a new row")
    void given_updateSendingIdOfOtherRow_should_createNewRowAndLeaveTheOtherRow(
        Owner owner, Kind kind) throws Exception {
      // Arrange
      Rows other = other(owner);
      assertOtherRowsStored(other);
      PayloadUpdateInput body = updateBody(kind, other, rowsOfWritten);

      // Act
      mvc.perform(update(rowsOfWritten.payload(), body)).andExpect(status().isOk());

      // Assert
      assertOtherRowUnchanged(kind, other);
      assertNewRowOfWritten(kind, other, rowsOfWritten.payload());
    }

    @Test
    @DisplayName(
        "given a payload with output parsers when an update sends the ids of its own output rows then"
            + " the rows are updated in place")
    void given_updateSendingIdsOfOwnOutputRows_should_updateThemInPlace() throws Exception {
      // Arrange
      PayloadUpdateInput body =
          ownRowsBody(rowsOfWritten.parser(), rowsOfWritten.element(), rowsOfWritten.group());

      // Act
      mvc.perform(update(rowsOfWritten.payload(), body)).andExpect(status().isOk());

      // Assert
      assertSoftly(
          soft -> {
            for (Kind kind : List.of(Kind.PARSER, Kind.ELEMENT, Kind.GROUP)) {
              soft.assertThat(ids(kind, rowsOfWritten))
                  .as("rows of the payload at level " + kind)
                  .containsExactly(rowsOfWritten.idOf(kind));
              soft.assertThat(values(kind, tenantA, rowsOfWritten.idOf(kind)))
                  .as("stored value at level " + kind)
                  .containsExactly(SUBMITTED_VALUES.get(kind));
            }
          });
    }

    @Test
    @DisplayName(
        "given a payload with a remediation when an update sends the id of its own remediation then"
            + " the remediation is updated in place")
    void given_updateSendingIdOfOwnRemediation_should_updateItInPlace() throws Exception {
      // Arrange
      PayloadUpdateInput body = updateBody(Kind.REMEDIATION, rowsOfWritten, rowsOfWritten);

      // Act
      mvc.perform(update(rowsOfWritten.payload(), body)).andExpect(status().isOk());

      // Assert
      assertSoftly(
          soft -> {
            soft.assertThat(ids(Kind.REMEDIATION, rowsOfWritten))
                .as("remediation rows of the payload")
                .containsExactly(rowsOfWritten.remediation());
            soft.assertThat(values(Kind.REMEDIATION, tenantA, rowsOfWritten.remediation()))
                .singleElement()
                .asString()
                .contains(SUBMITTED_TEXT);
          });
    }

    @ParameterizedTest(name = "[{index}] an own row sent twice at level {0}")
    @EnumSource(
        value = Kind.class,
        names = {"ELEMENT", "GROUP", "REMEDIATION"})
    @DisplayName(
        "given the id of an own row sent twice when an update is made then the row is updated once"
            + " and the other input gets a new row")
    void given_updateSendingOwnIdTwice_should_updateOnceAndCreateOne(Kind kind) throws Exception {
      // Arrange
      Rows own = rowsOfWritten;
      PayloadUpdateInput body = PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of());
      body.setName("updated-" + UUID.randomUUID());
      switch (kind) {
        case ELEMENT ->
            body.setOutputParsers(
                Set.of(
                    parserWith(
                        own.parser(),
                        ParserMode.STDERR,
                        element(own.element(), "firstKey", SUBMITTED_RULE, group(null, "$1")),
                        element(own.element(), "secondKey", SUBMITTED_RULE, group(null, "$1")))));
        case GROUP ->
            body.setOutputParsers(
                Set.of(
                    parserWith(
                        own.parser(),
                        ParserMode.STDERR,
                        element(
                            own.element(),
                            "submittedKey",
                            SUBMITTED_RULE,
                            group(own.group(), "$1"),
                            group(own.group(), "$3")))));
        case REMEDIATION ->
            body.setDetectionRemediations(
                List.of(
                    remediation(own.remediation(), platformA, "first"),
                    remediation(own.remediation(), platformA, "second")));
      }

      // Act
      mvc.perform(update(own.payload(), body)).andExpect(status().isOk());

      // Assert
      assertThat(ids(kind, own))
          .as("rows of the payload at level " + kind)
          .hasSize(2)
          .contains(own.idOf(kind));
    }
  }

  @Nested
  @DisplayName("A create of a new payload")
  class Creates {

    /**
     * For each owner, the levels at which a create sends the id of a row of another payload:
     * parser, element and remediation. The new payload has no row yet, so an element id goes under
     * a new parser, and a group id has no element of the payload to go under.
     */
    static Stream<Arguments> levelsOfACreate() {
      return ownersAnd(Kind.PARSER, Kind.ELEMENT, Kind.REMEDIATION);
    }

    @ParameterizedTest(name = "[{index}] a row of {0} sent by id at level {1}")
    @MethodSource("levelsOfACreate")
    @DisplayName(
        "given a row of another payload when a create sends its id then that row stays with its"
            + " payload and the new payload gets a new row")
    void given_createSendingIdOfOtherRow_should_createNewRowAndLeaveTheOtherRow(
        Owner owner, Kind kind) throws Exception {
      // Arrange
      Rows other = other(owner);
      assertOtherRowsStored(other);
      PayloadUpdateInput shape = updateBody(kind, other, null);
      PayloadCreateInput body =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of());
      body.setName("created-" + UUID.randomUUID());
      body.setOutputParsers(shape.getOutputParsers());
      body.setDetectionRemediations(shape.getDetectionRemediations());

      // Act
      String created = create(tenantA, body);

      // Assert
      assertOtherRowUnchanged(kind, other);
      assertNewRowOfWritten(kind, other, created);
    }
  }

  @Nested
  @DisplayName("An upsert by external id")
  class Upserts {

    static Stream<Arguments> outputLevels() {
      return ownersAnd(Kind.PARSER, Kind.ELEMENT, Kind.GROUP);
    }

    @ParameterizedTest(name = "[{index}] a row of {0} sent by id at level {1}")
    @MethodSource("outputLevels")
    @DisplayName(
        "given a row of another payload when an upsert of an existing payload sends its id then"
            + " that row stays with its payload and the payload written gets a new row")
    void given_upsertSendingIdOfOtherRow_should_createNewRowAndLeaveTheOtherRow(
        Owner owner, Kind kind) throws Exception {
      // Arrange
      String externalId = "child-rows-" + UUID.randomUUID();
      upsert(externalId, initialBody());
      String written = payloadOfExternalId(externalId);
      Rows own = rowsOf(tenantA, written);
      Rows other = other(owner);
      assertOtherRowsStored(other);

      // Act
      upsert(externalId, updateBody(kind, other, own));

      // Assert
      assertOtherRowUnchanged(kind, other);
      assertNewRowOfWritten(kind, other, written);
    }

    @Test
    @DisplayName(
        "given a payload created by an upsert when an upsert sends the ids of its own output rows"
            + " then the rows are updated in place")
    void given_upsertSendingIdsOfOwnRows_should_updateThemInPlace() throws Exception {
      // Arrange
      String externalId = "child-rows-" + UUID.randomUUID();
      upsert(externalId, initialBody());
      String written = payloadOfExternalId(externalId);
      Rows own = rowsOf(tenantA, written);
      PayloadUpdateInput second = ownRowsBody(own.parser(), own.element(), own.group());

      // Act
      upsert(externalId, second);

      // Assert
      assertSoftly(
          soft -> {
            soft.assertThat(ids(Kind.PARSER, own)).containsExactly(own.parser());
            soft.assertThat(ids(Kind.ELEMENT, own)).containsExactly(own.element());
            soft.assertThat(ids(Kind.GROUP, own)).containsExactly(own.group());
            soft.assertThat(values(Kind.GROUP, tenantA, own.group()))
                .containsExactly(SUBMITTED_INDEX);
          });
    }

    @ParameterizedTest(name = "[{index}] rows of a payload of {0} sent by id")
    @EnumSource(Owner.class)
    @DisplayName(
        "given rows of another payload when an upsert creates a new payload sending their ids then"
            + " those rows stay with their payload and the new payload gets new rows")
    void given_upsertOfNewPayloadSendingIdsOfOtherRows_should_createNewRowsAndLeaveTheOtherRows(
        Owner owner) throws Exception {
      // Arrange
      Rows other = other(owner);
      assertOtherRowsStored(other);
      List<String> before = snapshotBeforeWrite(other);
      String externalId = "child-rows-" + UUID.randomUUID();
      PayloadUpdateInput shape = PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of());
      shape.setOutputParsers(Set.of(parser(other.parser(), other.element(), other.group())));
      shape.setDetectionRemediations(
          List.of(remediation(other.remediation(), platformA, SUBMITTED_TEXT)));

      // Act
      upsert(externalId, shape);

      // Assert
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
      // Arrange
      String externalId = "child-rows-" + UUID.randomUUID();
      List<Long> countsBefore = rowCounts();
      upsert(externalId, initialBody());
      String written = payloadOfExternalId(externalId);
      Rows own = rowsOf(tenantA, written);
      List<Long> counts = rowCounts();
      // The witness of the counts: the first upsert added exactly its one parser, element and
      // group.
      assertThat(counts)
          .as("row counts after the first upsert")
          .containsExactly(
              countsBefore.get(0) + 1,
              countsBefore.get(1) + 1,
              countsBefore.get(2) + 1,
              countsBefore.get(3));
      PayloadUpdateInput sync = ownRowsBody(own.parser(), own.element(), own.group());

      // Act
      upsert(externalId, sync);
      List<Long> countsAfterFirstSync = rowCounts();
      upsert(externalId, sync);

      // Assert
      assertSoftly(
          soft -> {
            soft.assertThat(countsAfterFirstSync)
                .as("row counts after the first sync")
                .isEqualTo(counts);
            soft.assertThat(rowCounts()).as("row counts after the second sync").isEqualTo(counts);
            soft.assertThat(rowsOf(tenantA, written)).as("ids of the payload rows").isEqualTo(own);
            soft.assertThat(values(Kind.GROUP, tenantA, own.group()))
                .containsExactly(SUBMITTED_INDEX);
          });
    }
  }

  @Nested
  @DisplayName("Ids sent under a parent of the payload written")
  class NestedIds {

    /** A level-above case: where the id is found, relative to the parent it is sent under. */
    enum Nested {
      ELEMENT_OF_OTHER_OWN_PARSER,
      OWN_PARSER_SENT_TWICE,
      ELEMENT_OF_OTHER_TENANT_UNDER_OWN_PARSER,
      ELEMENT_OF_OTHER_PAYLOAD_UNDER_OWN_PARSER
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @EnumSource(Nested.class)
    @DisplayName(
        "given ids of rows under another parent when an update sends them under a parser of the"
            + " payload then no row of another parent moves and the payload gets new rows")
    void given_updateSendingNestedIdsOfOtherParent_should_notMoveAnyRow(Nested nested)
        throws Exception {
      // Arrange
      TwoParsers written = createTwoParserPayload();
      List<String> beforeInA = snapshotBeforeWrite(rowsOfOtherInTenantA);
      List<String> beforeInB = snapshotBeforeWrite(rowsOfOtherInTenantB);
      Rows foreign =
          nested == Nested.ELEMENT_OF_OTHER_TENANT_UNDER_OWN_PARSER
              ? rowsOfOtherInTenantB
              : rowsOfOtherInTenantA;
      assertOtherRowsStored(foreign);
      PayloadUpdateInput body = PayloadInputFixture.getDefaultCommandPayloadUpdateInput(List.of());
      body.setName("updated-" + UUID.randomUUID());
      body.setOutputParsers(nestedParsers(nested, written, foreign));

      // Act
      mvc.perform(update(written.payload(), body)).andExpect(status().isOk());

      // Assert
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
                  soft.assertThat(parents(Kind.ELEMENT, tenantA, written.elementTwo()))
                      .as("parser owning the element sent under another parser")
                      .containsExactly(written.parserTwo());
                  soft.assertThat(parents(Kind.GROUP, tenantA, written.groupTwo()))
                      .as("element owning the group sent with it")
                      .containsExactly(written.elementTwo());
                  soft.assertThat(
                          idsUnder(Kind.ELEMENT, tenantA, written.payload(), written.parserOne()))
                      .as("elements of the parser the id is sent under")
                      .hasSize(1)
                      .doesNotContain(written.elementTwo());
                  soft.assertThat(ids(Kind.ELEMENT, tenantA, written.payload()))
                      .as("element rows of the payload")
                      .hasSize(2);
                });
        case OWN_PARSER_SENT_TWICE ->
            assertSoftly(
                soft -> {
                  soft.assertThat(parents(Kind.PARSER, tenantA, written.parserOne()))
                      .as("payload owning the parser sent twice")
                      .containsExactly(written.payload());
                  soft.assertThat(ids(Kind.PARSER, tenantA, written.payload()))
                      .as("parser rows of the payload")
                      .hasSize(2)
                      .contains(written.parserOne());
                  soft.assertThat(parents(Kind.ELEMENT, tenantA, written.elementOne()))
                      .as("parser owning the element sent under both inputs")
                      .containsExactly(written.parserOne());
                  soft.assertThat(ids(Kind.ELEMENT, tenantA, written.payload()))
                      .as("element rows of the payload")
                      .hasSize(2)
                      .contains(written.elementOne());
                  soft.assertThat(parents(Kind.GROUP, tenantA, written.groupOne()))
                      .as("element owning the group sent under both inputs")
                      .containsExactly(written.elementOne());
                  soft.assertThat(ids(Kind.GROUP, tenantA, written.payload()))
                      .as("group rows of the payload")
                      .hasSize(2)
                      .contains(written.groupOne());
                });
        case ELEMENT_OF_OTHER_TENANT_UNDER_OWN_PARSER, ELEMENT_OF_OTHER_PAYLOAD_UNDER_OWN_PARSER ->
            assertSoftly(
                soft -> {
                  assertOtherRowUnchanged(Kind.ELEMENT, foreign);
                  assertOtherRowUnchanged(Kind.GROUP, foreign);
                  soft.assertThat(ids(Kind.PARSER, tenantA, written.payload()))
                      .as("parser rows of the payload")
                      .containsExactly(written.parserOne());
                  soft.assertThat(ids(Kind.ELEMENT, tenantA, written.payload()))
                      .as("element rows of the payload")
                      .singleElement()
                      .isNotEqualTo(foreign.element());
                  soft.assertThat(ids(Kind.GROUP, tenantA, written.payload()))
                      .as("group rows of the payload")
                      .singleElement()
                      .isNotEqualTo(foreign.group());
                });
      }
    }

    private Set<OutputParserInput> nestedParsers(Nested nested, TwoParsers written, Rows foreign) {
      return switch (nested) {
        case ELEMENT_OF_OTHER_OWN_PARSER ->
            Set.of(
                parserOf(
                    written.parserOne(),
                    written.elementTwo(),
                    null,
                    ParserMode.STDOUT,
                    "sentOneKey",
                    "one-(.*)"),
                parserOf(
                    written.parserTwo(),
                    written.elementTwo(),
                    written.groupTwo(),
                    ParserMode.STDERR,
                    "sentTwoKey",
                    "two-(.*)"));
        case OWN_PARSER_SENT_TWICE ->
            Set.of(
                parserOf(
                    written.parserOne(),
                    written.elementOne(),
                    written.groupOne(),
                    ParserMode.STDOUT,
                    "sentOneKey",
                    "one-(.*)"),
                parserOf(
                    written.parserOne(),
                    written.elementOne(),
                    written.groupOne(),
                    ParserMode.STDERR,
                    "sentTwoKey",
                    "two-(.*)"));
        case ELEMENT_OF_OTHER_TENANT_UNDER_OWN_PARSER, ELEMENT_OF_OTHER_PAYLOAD_UNDER_OWN_PARSER ->
            Set.of(
                parserOf(
                    written.parserOne(),
                    foreign.element(),
                    foreign.group(),
                    ParserMode.STDOUT,
                    "sentOneKey",
                    "one-(.*)"));
      };
    }
  }

  // -- Assertions --

  private void assertOtherRowsStored(Rows other) {
    assertSoftly(
        soft -> {
          for (Kind kind : Kind.values()) {
            soft.assertThat(parents(kind, other.tenant(), other.idOf(kind)))
                .as("parent of the row stored at level " + kind)
                .containsExactly(other.parentOf(kind));
          }
        });
  }

  /** The row sent by id stays with its parent, with its stored values. */
  private void assertOtherRowUnchanged(Kind kind, Rows other) {
    String id = other.idOf(kind);
    assertSoftly(
        soft -> {
          soft.assertThat(parents(kind, other.tenant(), id))
              .as("parent of the row sent by id at level " + kind)
              .containsExactly(other.parentOf(kind));
          AbstractStringAssert<?> value =
              soft.assertThat(values(kind, other.tenant(), id))
                  .as("stored value of the row sent by id at level " + kind)
                  .singleElement()
                  .asString();
          if (kind == Kind.REMEDIATION) {
            value.contains(OTHER_VALUES.get(kind));
          } else {
            value.isEqualTo(OTHER_VALUES.get(kind));
          }
        });
  }

  /** The payload written holds one row with the submitted values, under an id of its own. */
  private void assertNewRowOfWritten(Kind kind, Rows other, String written) {
    AbstractStringAssert<?> key =
        assertThat(keys(kind, tenantA, written))
            .as("rows of the payload written at level " + kind)
            .singleElement()
            .asString();
    if (kind == Kind.REMEDIATION) {
      key.contains(SUBMITTED_VALUES.get(kind));
    } else {
      key.startsWith(SUBMITTED_VALUES.get(kind) + ":");
    }
    key.doesNotContain(other.idOf(kind));
  }

  /** The rows of a payload as stored, sorted, with their ids. */
  private List<String> snapshot(Rows rows) {
    return Stream.of(Kind.values())
        .flatMap(kind -> keys(kind, rows.tenant(), rows.payload()).stream())
        .sorted()
        .toList();
  }

  /**
   * The snapshot taken before the write, with the witness of the comparison made after it: the read
   * finds the four rows the payload holds from its creation. The snapshot taken after the write has
   * no such check, so a row that moves fails the equality assertion that names the effect.
   */
  private List<String> snapshotBeforeWrite(Rows rows) {
    List<String> snapshot = snapshot(rows);
    assertThat(snapshot)
        .as("rows of the payload " + rows.payload() + " before the write")
        .hasSize(4);
    return snapshot;
  }

  // -- Reads: from the database, never from the session, in the scope of the tenant owning the rows

  private <T> T read(String tenant, Supplier<T> work) {
    entityManager.flush();
    entityManager.clear();
    return tenantTx.executeOnCurrentTransaction(TxCtx.forTenant(tenant), work::get);
  }

  /** The id held by a reference, without loading what it refers to; null for no reference. */
  private String idOf(Object reference) {
    if (reference == null) {
      return null;
    }
    return (String)
        entityManager.getEntityManagerFactory().getPersistenceUnitUtil().getIdentifier(reference);
  }

  private Row row(OutputParser parser) {
    return new Row(parser.getId(), idOf(parser.getPayload()), parser.getMode().name());
  }

  private Row row(ContractOutputElement element) {
    return new Row(element.getId(), idOf(element.getOutputParser()), element.getRule());
  }

  private Row row(RegexGroup group) {
    return new Row(group.getId(), idOf(group.getContractOutputElement()), group.getIndexValues());
  }

  private Row row(DetectionRemediation remediation) {
    return new Row(remediation.getId(), idOf(remediation.getPayload()), remediation.getValues());
  }

  /** The row of the given id: empty when it is not stored. */
  private List<Row> stored(Kind kind, String tenant, String id) {
    return read(
        tenant,
        () ->
            switch (kind) {
              case PARSER -> outputParserRepository.findById(id).map(this::row).stream().toList();
              case ELEMENT ->
                  contractOutputElementRepository.findById(id).map(this::row).stream().toList();
              case GROUP -> regexGroupRepository.findById(id).map(this::row).stream().toList();
              case REMEDIATION ->
                  detectionRemediationRepository.findById(id).map(this::row).stream().toList();
            });
  }

  /** The rows of the given level held by a payload. */
  private List<Row> storedOf(Kind kind, String tenant, String payload) {
    return read(
        tenant,
        () -> {
          Payload stored =
              payloadRepository
                  .findById(payload)
                  .orElseThrow(() -> new AssertionError("payload not readable: " + payload));
          Stream<ContractOutputElement> elements =
              stored.getOutputParsers().stream()
                  .flatMap(parser -> parser.getContractOutputElements().stream());
          return switch (kind) {
            case PARSER -> stored.getOutputParsers().stream().map(this::row).toList();
            case ELEMENT -> elements.map(this::row).toList();
            case GROUP ->
                elements.flatMap(e -> e.getRegexGroups().stream()).map(this::row).toList();
            case REMEDIATION -> stored.getDetectionRemediations().stream().map(this::row).toList();
          };
        });
  }

  private List<String> parents(Kind kind, String tenant, String id) {
    return stored(kind, tenant, id).stream().map(Row::parent).toList();
  }

  private List<String> values(Kind kind, String tenant, String id) {
    return stored(kind, tenant, id).stream().map(Row::value).toList();
  }

  private List<String> ids(Kind kind, String tenant, String payload) {
    return storedOf(kind, tenant, payload).stream().map(Row::id).toList();
  }

  private List<String> ids(Kind kind, Rows rows) {
    return ids(kind, rows.tenant(), rows.payload());
  }

  private List<String> idsUnder(Kind kind, String tenant, String payload, String parent) {
    return storedOf(kind, tenant, payload).stream()
        .filter(row -> parent.equals(row.parent()))
        .map(Row::id)
        .toList();
  }

  private List<String> keys(Kind kind, String tenant, String payload) {
    return storedOf(kind, tenant, payload).stream().map(Row::key).toList();
  }

  private List<String> tenantOfPayload(String tenant, String payload) {
    return read(
        tenant,
        () ->
            payloadRepository.findById(payload).map(p -> p.getTenant().getId()).stream().toList());
  }

  /** The number of rows of the four tables, every payload together. */
  private List<Long> rowCounts() {
    return read(
        tenantA,
        () ->
            List.of(
                outputParserRepository.count(),
                contractOutputElementRepository.count(),
                regexGroupRepository.count(),
                detectionRemediationRepository.count()));
  }

  private String payloadOfExternalId(String externalId) {
    List<String> ids =
        read(
            tenantA,
            () ->
                payloadRepository
                    .findAllByTenantIdAndIdentityExternalId(tenantA, externalId)
                    .stream()
                    .map(Payload::getId)
                    .toList());
    assertThat(ids).hasSize(1);
    return ids.get(0);
  }

  private Rows rowsOf(String tenant, String payload) {
    return new Rows(
        tenant,
        payload,
        only(ids(Kind.PARSER, tenant, payload)),
        only(ids(Kind.ELEMENT, tenant, payload)),
        only(ids(Kind.GROUP, tenant, payload)),
        ids(Kind.REMEDIATION, tenant, payload).stream().findFirst().orElse(null));
  }

  private static String only(List<String> values) {
    assertThat(values).hasSize(1);
    return values.get(0);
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

  private static RegexGroupInput group(String id, String indexValues) {
    return RegexGroupInputFixture.createRegexGroupInput(id, SUBMITTED_FIELD, indexValues);
  }

  private static ContractOutputElementInput element(
      String id, String key, String rule, RegexGroupInput... groups) {
    return ContractOutputElementInputFixture.createContractOutputElementInput(
        id, key, rule, Set.of(groups));
  }

  private static OutputParserInput parserWith(
      String id, ParserMode mode, ContractOutputElementInput... elements) {
    return OutputParserInputFixture.createOutputParserInput(id, mode, Set.of(elements));
  }

  /** A parser with one element holding one group, each sent under the given id. */
  private static OutputParserInput parserOf(
      String parserId, String elementId, String groupId, ParserMode mode, String key, String rule) {
    return parserWith(
        parserId, mode, element(elementId, key, rule, group(groupId, SUBMITTED_INDEX)));
  }

  /** A parser, its element and its group, holding the submitted values. */
  private static OutputParserInput parser(String parserId, String elementId, String groupId) {
    return parserOf(
        parserId, elementId, groupId, ParserMode.STDERR, "submittedKey", SUBMITTED_RULE);
  }

  private static DetectionRemediationInput remediation(String id, String platform, String text) {
    return DetectionRemediationFixture.createDetectionRemediationInput(id, platform, text);
  }

  // -- Requests and fixtures --

  private Rows other(Owner owner) {
    return owner == Owner.OTHER_TENANT ? rowsOfOtherInTenantB : rowsOfOtherInTenantA;
  }

  private MockHttpServletRequestBuilder update(String payload, PayloadUpdateInput body)
      throws Exception {
    return put(TENANT_PAYLOAD_URI + "/" + payload, tenantA)
        .contentType(MediaType.APPLICATION_JSON)
        .content(asJsonString(body))
        .with(csrf());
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

  private TwoParsers createTwoParserPayload() throws Exception {
    PayloadCreateInput input =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of());
    input.setName("two-parsers-" + UUID.randomUUID());
    input.setOutputParsers(
        Set.of(
            parserOf(null, null, null, ParserMode.STDOUT, "oneKey", "one-(.*)"),
            parserOf(null, null, null, ParserMode.STDERR, "twoKey", "two-(.*)")));
    String payload = create(tenantA, input);
    List<String> parsers = ids(Kind.PARSER, tenantA, payload);
    assertThat(parsers).hasSize(2);
    String elementOne = only(idsUnder(Kind.ELEMENT, tenantA, payload, parsers.get(0)));
    String elementTwo = only(idsUnder(Kind.ELEMENT, tenantA, payload, parsers.get(1)));
    return new TwoParsers(
        payload,
        parsers.get(0),
        elementOne,
        only(idsUnder(Kind.GROUP, tenantA, payload, elementOne)),
        parsers.get(1),
        elementTwo,
        only(idsUnder(Kind.GROUP, tenantA, payload, elementTwo)));
  }

  private Rows createPayload(String tenant, String platform, String name, Seed seed)
      throws Exception {
    PayloadCreateInput input =
        PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of());
    input.setName(name + "-" + UUID.randomUUID());
    RegexGroupInput group =
        RegexGroupInputFixture.createRegexGroupInput(null, seed.field(), seed.index());
    input.setOutputParsers(
        Set.of(parserWith(null, seed.mode(), element(null, name + "Key", seed.rule(), group))));
    input.setDetectionRemediations(List.of(remediation(null, platform, seed.text())));
    return rowsOf(tenant, create(tenant, input));
  }

  /** Creates the payload in the tenant and returns its id. */
  private String create(String tenant, PayloadCreateInput input) throws Exception {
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
    return JsonPath.read(response, "$.payload_id");
  }

  private String savePlatform(String tenant) {
    SecurityPlatform platform =
        SecurityPlatformFixture.createDefault("Platform " + UUID.randomUUID(), "EDR");
    platform.setTenant(new Tenant(tenant));
    return securityPlatformComposer.forSecurityPlatform(platform).persist().get().getId();
  }
}
