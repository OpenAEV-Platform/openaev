package io.openaev.rest.helper;

import static io.openaev.config.TxCtxArgumentResolver.TENANT_IDS_HEADER;
import static io.openaev.rest.helper.RestBehavior.TENANT_ACCESS_DENIED;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.IntegrationTest;
import io.openaev.api.threat_arsenal.ThreatArsenalApi;
import io.openaev.api.threat_arsenal.ThreatArsenalApiExporter;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.rest.asset.endpoint.EndpointApi;
import io.openaev.rest.exception.TenantScopeForbiddenException;
import io.openaev.rest.mapper.MapperApi;
import io.openaev.utils.CsvType;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.tenants.TenantComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;

/**
 * A refusal of the endpoint export answers in the format the client accepts: JSON when it accepts
 * it, and otherwise the scope rule or the tenant refusal as plain text, or an empty body. The other
 * routes answer in the format their converters negotiate. The description of the export names its
 * CSV answer.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Answer of a refused request by accepted media type")
class ForbiddenAnswerNegotiationTest extends IntegrationTest {

  private static final String TEXT_CSV = "text/csv";
  private static final String EXPORT_CSV_ROUTE = MapperApi.MAPPER_URI + MapperApi.EXPORT_CSV_URI;
  private static final String TENANT_EXPORT_CSV_ROUTE =
      MapperApi.TENANT_MAPPER_URI + MapperApi.EXPORT_CSV_URI;
  private static final String ENDPOINT_SEARCH_ROUTE = EndpointApi.ENDPOINT_URI + "/search";
  private static final String CLASS_NAME = "io.openaev.rest.helper.ForbiddenAnswerNegotiationTest";
  private static final String MIXED_ACCEPT =
      TEXT_CSV + ", " + MediaType.APPLICATION_JSON_VALUE + ";q=0.9";
  private static final String JSON_REFUSED = MediaType.APPLICATION_JSON_VALUE + ";q=0";
  private static final String PROFILED_JSON = MediaType.APPLICATION_JSON_VALUE + ";profile=v1";
  private static final String UTF8_JSON = MediaType.APPLICATION_JSON_VALUE + ";Charset=UTF-8";
  private static final String ALL_ACCEPTED = MediaType.ALL_VALUE + ";q=1";
  private static final String JSON_WEIGHTED = MediaType.APPLICATION_JSON_VALUE + ";q=0.8";
  private static final String JSON_SUFFIX_RANGE = "application/*+json";
  private static final String UNSUPPORTED_CHARSET_JSON =
      MediaType.APPLICATION_JSON_VALUE + ";charset=x-custom";
  // Every character of an RFC 7230 token that is not a letter or a digit, then one of each.
  private static final String TOKEN_CHARS = "!#$%&'*+-.^_`|~09azAZ";
  // Characters that end a token or cannot be part of one; a value holding one is malformed.
  private static final String NOT_TOKEN_CHARS = "/()<>@:\\\"[]?={} \t\u00e9";
  // Lengths of a parameter value: about what a server accepts, and far beyond it.
  private static final int[] PARAMETER_LENGTHS = {8_000, 100_000, 1_000_000};
  private static final String THREAT_ARSENAL_EXPORT_ROUTE =
      ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL + ThreatArsenalApiExporter.EXPORT_CSV_URI;

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantComposer tenantComposer;

  private final Logger resolverLog =
      (Logger) LoggerFactory.getLogger(ExceptionHandlerExceptionResolver.class);
  private final ListAppender<ILoggingEvent> resolverEvents = new ListAppender<>();
  private Level configuredLevel;

  @BeforeEach
  void resetAndCaptureResolverLog() {
    tenantComposer.reset();
    configuredLevel = resolverLog.getLevel();
    resolverLog.setLevel(Level.WARN);
    resolverEvents.list.clear();
    resolverEvents.start();
    resolverLog.addAppender(resolverEvents);
  }

  @AfterEach
  void releaseResolverLog() {
    resolverLog.detachAppender(resolverEvents);
    resolverLog.setLevel(configuredLevel);
  }

  /** The plain route, scoped by the tenant header, and the routes of the tenant that export CSV. */
  enum ExportRoute {
    PLAIN(EXPORT_CSV_ROUTE),
    TENANT(TENANT_EXPORT_CSV_ROUTE),
    THREAT_ARSENAL(THREAT_ARSENAL_EXPORT_ROUTE);

    final String uri;

    ExportRoute(String uri) {
      this.uri = uri;
    }
  }

  // A client that accepts JSON, or plain text, is answered in that format on any route.
  static Stream<Arguments> acceptFieldsOfTenantRefusal() {
    return Stream.of(
        Arguments.of(EXPORT_CSV_ROUTE, List.of(), MediaType.APPLICATION_JSON_VALUE),
        Arguments.of(
            EXPORT_CSV_ROUTE,
            List.of(MediaType.APPLICATION_JSON_VALUE),
            MediaType.APPLICATION_JSON_VALUE),
        Arguments.of(EXPORT_CSV_ROUTE, List.of(MIXED_ACCEPT), MediaType.APPLICATION_JSON_VALUE),
        Arguments.of(
            EXPORT_CSV_ROUTE, List.of(MediaType.TEXT_PLAIN_VALUE), MediaType.TEXT_PLAIN_VALUE),
        Arguments.of(ENDPOINT_SEARCH_ROUTE, List.of(), MediaType.APPLICATION_JSON_VALUE));
  }

  // Each element is the list of the Accept header fields of one request.
  static Stream<List<String>> acceptFieldsAllowingJson() {
    return Stream.concat(
        Stream.concat(acceptFieldsWithMalformedCharset(), acceptFieldsWithLongParameter()),
        Stream.of(
            List.of(),
            List.of(MediaType.APPLICATION_JSON_VALUE),
            List.of(MediaType.ALL_VALUE),
            List.of(MIXED_ACCEPT),
            List.of(TEXT_CSV, MediaType.APPLICATION_JSON_VALUE),
            List.of(MediaType.TEXT_PLAIN_VALUE + ", " + MediaType.APPLICATION_JSON_VALUE),
            List.of("not a media type"),
            List.of(PROFILED_JSON + ";q=0, " + ALL_ACCEPTED),
            List.of("application/*;profile=v1;q=0, " + ALL_ACCEPTED),
            List.of(UTF8_JSON),
            List.of(JSON_REFUSED, JSON_WEIGHTED),
            List.of(JSON_WEIGHTED, JSON_REFUSED),
            List.of(UTF8_JSON + ";q=0, " + MediaType.APPLICATION_JSON_VALUE),
            List.of(JSON_SUFFIX_RANGE + ";q=0, " + ALL_ACCEPTED),
            List.of("application/*"),
            List.of(MediaType.ALL_VALUE + ";q=0, " + MediaType.APPLICATION_JSON_VALUE),
            List.of(TEXT_CSV + ", " + MediaType.APPLICATION_JSON_VALUE + ";q=high"),
            List.of(""),
            List.of(UNSUPPORTED_CHARSET_JSON),
            List.of(UNSUPPORTED_CHARSET_JSON + ";q=0.5"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=;q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=\"\";q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=\"  \";q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset= ;q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=\"utf-8;q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0;charset=\"utf-8"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0;charset="),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0;charset=\"\""),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=utf-8\";q=0"),
            List.of(TEXT_CSV + ", " + MediaType.APPLICATION_JSON_VALUE + ";charset=;q=0"),
            List.of(
                MediaType.APPLICATION_JSON_VALUE + ";charset=utf-8;q=0, application/json;q=0.5"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0.001"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=1.5"),
            // A charset parameter without a value, or a value that is not one token.
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset;q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0;charset"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=utf-8;charset=x/y;q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";CHARSET=utf/8;q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";charset = utf/8;q=0"),
            // A quote that is never closed, a backslash that ends the field.
            List.of(MediaType.APPLICATION_JSON_VALUE + ";profile=\"a;charset=x-custom;q=0"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0;profile=\"a\\"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0;x=a\\"),
            List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0;charset=\"utf-8\\\"")));
  }

  // A long value does not change the answer, bare or quoted.
  static Stream<List<String>> acceptFieldsWithLongParameter() {
    return IntStream.of(PARAMETER_LENGTHS)
        .mapToObj(
            length ->
                List.of(
                    TEXT_CSV
                        + ";profile=\""
                        + "a".repeat(length)
                        + "\", "
                        + MediaType.APPLICATION_JSON_VALUE));
  }

  static Stream<List<String>> acceptFieldsRefusingJsonWithLongParameter() {
    return IntStream.of(PARAMETER_LENGTHS)
        .boxed()
        .flatMap(
            length ->
                Stream.of(
                    List.of(
                        JSON_REFUSED + ", " + TEXT_CSV + ";profile=\"" + "a".repeat(length) + "\""),
                    List.of(JSON_REFUSED + ", " + TEXT_CSV + ";profile=" + "a".repeat(length))));
  }

  // A charset value that is not a token, bare or quoted, makes the header malformed, so JSON is
  // accepted although the range has q=0.
  static Stream<List<String>> acceptFieldsWithMalformedCharset() {
    Stream<String> values =
        NOT_TOKEN_CHARS
            .chars()
            .mapToObj(c -> String.valueOf((char) c))
            .flatMap(
                separator ->
                    Stream.of(
                        "utf" + separator + "8",
                        // Blanks after a bare token are optional whitespace, not part of it.
                        separator.isBlank() ? "utf-8\"" : "utf-8" + separator,
                        "\"utf-8" + separator + "\""));
    Stream<String> others =
        Stream.of(
            "\"",
            "\"\"",
            "\"utf;8\"",
            "\"utf,8\"",
            "\"a\\\"b\"",
            "\",\"",
            "\"utf-8\"x",
            "\"a\\\\b\"",
            "\"ISO_8859-1:1987\"",
            "ISO_8859-1:1987");
    return Stream.concat(values, others)
        .map(value -> List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=" + value + ";q=0"));
  }

  static Stream<List<String>> acceptFieldsRefusingJson() {
    return Stream.concat(
        acceptFieldsRefusingJsonWithLongParameter(), acceptFieldsRefusingJsonRows());
  }

  private static Stream<List<String>> acceptFieldsRefusingJsonRows() {
    return Stream.of(
        List.of(MediaType.TEXT_PLAIN_VALUE),
        List.of(TEXT_CSV),
        List.of(TEXT_CSV + ", " + JSON_REFUSED),
        List.of(JSON_REFUSED + ", " + ALL_ACCEPTED),
        List.of(ALL_ACCEPTED + ", " + JSON_REFUSED),
        List.of(JSON_REFUSED),
        List.of(TEXT_CSV + ", " + PROFILED_JSON + ";q=1"),
        List.of(PROFILED_JSON + ";q=1, " + TEXT_CSV),
        List.of(UTF8_JSON + ";q=0, " + ALL_ACCEPTED),
        List.of(JSON_SUFFIX_RANGE),
        List.of(UNSUPPORTED_CHARSET_JSON + ";q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=utf-8;q=0"),
        List.of(UTF8_JSON + ";q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=\"utf-8\";q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0;charset=x-custom"),
        List.of(TEXT_CSV + ";charset=x-custom, " + JSON_REFUSED),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";profile=\"a;charset=b\";q=0, " + TEXT_CSV),
        List.of("APPLICATION/JSON;CHARSET=\"UTF-8\";Q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + "; charset=utf-8; q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=utf-8 ;q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=" + TOKEN_CHARS + ";q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=\"" + TOKEN_CHARS + "\";q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=\"x\\-custom\";q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset = utf-8;q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=utf-8;charset=x-custom;q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";;q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";charset=utf-8;;q=0"),
        // A quote, a comma and a semicolon inside a quoted string are not delimiters.
        List.of(MediaType.APPLICATION_JSON_VALUE + ";profile=\"a\\\"b;charset=x/y\";q=0"),
        List.of(
            MediaType.APPLICATION_JSON_VALUE + ";profile=\"a, " + TEXT_CSV + ";charset=x/y\";q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + " ;q=0"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0.000"),
        List.of(MediaType.APPLICATION_JSON_VALUE + ";q=0.0, " + TEXT_CSV + ";charset=utf-8"),
        List.of(TEXT_CSV + ";charset=utf-8"));
  }

  // The refusal in every tenant of the scope shares the decision: one row per answer format.
  static Stream<List<String>> acceptFieldsSampleAllowingJson() {
    return Stream.of(List.of(), List.of(MediaType.ALL_VALUE), List.of(MIXED_ACCEPT));
  }

  static Stream<List<String>> acceptFieldsSampleRefusingJson() {
    return Stream.of(List.of(TEXT_CSV), List.of(JSON_REFUSED));
  }

  // The other routes answer in the format their converters negotiate.
  static Stream<Arguments> otherRouteAnswers() {
    return Stream.of(
        Arguments.of(List.of(), MediaType.APPLICATION_JSON_VALUE),
        Arguments.of(List.of(MediaType.APPLICATION_JSON_VALUE), MediaType.APPLICATION_JSON_VALUE),
        Arguments.of(
            List.of(MediaType.APPLICATION_PROBLEM_JSON_VALUE),
            MediaType.APPLICATION_PROBLEM_JSON_VALUE),
        Arguments.of(List.of(MediaType.TEXT_PLAIN_VALUE), MediaType.TEXT_PLAIN_VALUE));
  }

  @Nested
  @DisplayName("Right held in some tenants of the scope only")
  class PartialRefusal {

    @ParameterizedTest(name = "accepting {0}")
    @MethodSource(CLASS_NAME + "#acceptFieldsAllowingJson")
    @DisplayName("given a client that accepts JSON, should answer the scope rule in JSON")
    void given_clientAcceptingJson_should_answerScopeRuleInJson(List<String> accepted)
        throws Exception {
      // Arrange
      String scope = arrangeTwoTenantScope();

      // Act
      MockHttpServletResponse response = post(EXPORT_CSV_ROUTE, scope, accepted);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(403);
      assertThat(response.getContentType())
          .as("media type of the refusal")
          .startsWith(MediaType.APPLICATION_JSON_VALUE);
      assertThatJson(response.getContentAsString())
          .node("message")
          .isEqualTo(TenantScopeForbiddenException.MESSAGE);
      assertThat(resolverEvents.list).as("failures of the exception handlers").isEmpty();
    }

    @ParameterizedTest(name = "accepting {0}")
    @MethodSource(CLASS_NAME + "#acceptFieldsRefusingJson")
    @DisplayName("given a client that does not accept JSON, should answer the scope rule as text")
    void given_clientNotAcceptingJson_should_answerScopeRuleAsText(List<String> accepted)
        throws Exception {
      // Arrange
      String scope = arrangeTwoTenantScope();

      // Act
      MockHttpServletResponse response = post(EXPORT_CSV_ROUTE, scope, accepted);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(403);
      assertThat(response.getContentType())
          .as("media type of the refusal")
          .startsWith(MediaType.TEXT_PLAIN_VALUE);
      assertThat(response.getContentAsString())
          .as("the refusal names the scope rule")
          .contains(TenantScopeForbiddenException.MESSAGE);
      assertThat(resolverEvents.list).as("failures of the exception handlers").isEmpty();
    }

    @ParameterizedTest(name = "accepting {0}")
    @MethodSource(CLASS_NAME + "#otherRouteAnswers")
    @DisplayName("given a route that is not the export, should answer in the format of its media")
    void given_routeOtherThanTheExport_should_answerInTheFormatOfItsMedia(
        List<String> accepted, String expectedType) throws Exception {
      // Arrange
      String scope = arrangeTwoTenantScope();

      // Act
      MockHttpServletResponse response = post(ENDPOINT_SEARCH_ROUTE, scope, accepted);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint search").isEqualTo(403);
      assertThat(response.getContentType())
          .as("media type of the refusal")
          .startsWith(expectedType);
      if (MediaType.TEXT_PLAIN_VALUE.equals(expectedType)) {
        assertThat(response.getContentAsString())
            .as("the refusal names the scope rule")
            .contains(TenantScopeForbiddenException.MESSAGE);
      } else {
        assertThatJson(response.getContentAsString())
            .node("message")
            .isEqualTo(TenantScopeForbiddenException.MESSAGE);
      }
      assertThat(resolverEvents.list).as("failures of the exception handlers").isEmpty();
    }
  }

  @Nested
  @DisplayName("Right held in no tenant of the scope")
  class TotalRefusal {

    @ParameterizedTest(name = "accepting {0}")
    @MethodSource(CLASS_NAME + "#acceptFieldsSampleRefusingJson")
    @DisplayName("given a client that does not accept JSON, should answer without a body")
    void given_clientNotAcceptingJson_should_answerWithoutBody(List<String> accepted)
        throws Exception {
      // Arrange
      tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
      testUserHolder.refreshSecurityContext();

      // Act
      MockHttpServletResponse response =
          post(EXPORT_CSV_ROUTE, Tenant.DEFAULT_TENANT_UUID, accepted);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(403);
      assertThat(response.getContentAsString()).as("body of the refusal").isEmpty();
      assertThat(resolverEvents.list).as("failures of the exception handlers").isEmpty();
    }

    @ParameterizedTest(name = "accepting {0}")
    @MethodSource(CLASS_NAME + "#acceptFieldsSampleAllowingJson")
    @DisplayName("given a client that accepts JSON, should answer in JSON")
    void given_clientAcceptingJson_should_answerInJson(List<String> accepted) throws Exception {
      // Arrange
      tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
      testUserHolder.refreshSecurityContext();

      // Act
      MockHttpServletResponse response =
          post(EXPORT_CSV_ROUTE, Tenant.DEFAULT_TENANT_UUID, accepted);

      // Assert
      assertThat(response.getStatus()).as("status of the endpoint export").isEqualTo(403);
      assertThat(response.getContentType())
          .as("media type of the refusal")
          .startsWith(MediaType.APPLICATION_JSON_VALUE);
      assertThatJson(response.getContentAsString())
          .node("message")
          .isEqualTo(HttpStatus.FORBIDDEN.getReasonPhrase());
      assertThat(resolverEvents.list).as("failures of the exception handlers").isEmpty();
    }
  }

  @Nested
  @DisplayName("Tenant selected without being a member of it")
  class TenantNotSelectable {

    @ParameterizedTest(name = "on the {0} route")
    @EnumSource(ExportRoute.class)
    @DisplayName("given a client that accepts CSV only, should answer the refusal as plain text")
    void given_clientAcceptingCsvOnly_should_answerRefusalAsPlainText(ExportRoute route)
        throws Exception {
      // Arrange
      String otherTenantId = arrangeTenantOfOthers();

      // Act
      MockHttpServletResponse response = postToTenant(route, otherTenantId, List.of(TEXT_CSV));

      // Assert
      assertThat(response.getStatus()).as("status of the export").isEqualTo(403);
      assertThat(response.getContentType())
          .as("media type of the refusal")
          .startsWith(MediaType.TEXT_PLAIN_VALUE);
      assertThat(response.getContentAsString())
          .as("body of the refusal")
          .isEqualTo(TENANT_ACCESS_DENIED);
      assertThat(resolverEvents.list).as("failures of the exception handlers").isEmpty();
    }

    @ParameterizedTest(name = "{0} accepting {1}")
    @MethodSource(CLASS_NAME + "#acceptFieldsOfTenantRefusal")
    @DisplayName("given a client that accepts JSON or plain text, should answer in that format")
    void given_clientAcceptingJsonOrText_should_answerInThatFormat(
        String uri, List<String> accepted, String expectedType) throws Exception {
      // Arrange
      String otherTenantId = arrangeTenantOfOthers();

      // Act
      MockHttpServletResponse response = post(uri, otherTenantId, accepted);

      // Assert
      assertThat(response.getStatus()).as("status of the export").isEqualTo(403);
      assertThat(response.getContentType())
          .as("media type of the refusal")
          .startsWith(expectedType);
      if (MediaType.TEXT_PLAIN_VALUE.equals(expectedType)) {
        assertThat(response.getContentAsString())
            .as("plain text body of the refusal")
            .isEqualTo(TENANT_ACCESS_DENIED);
      } else {
        assertThatJson(response.getContentAsString())
            .node("message")
            .isEqualTo(TENANT_ACCESS_DENIED);
      }
      assertThat(resolverEvents.list).as("failures of the exception handlers").isEmpty();
    }
  }

  @Nested
  @DisplayName("Description of the export")
  class ExportDescription {

    @Value("${springdoc.api-docs.path:/v3/api-docs}")
    private String apiDocsPath;

    @ParameterizedTest(name = "of the route {0}")
    @ValueSource(strings = {EXPORT_CSV_ROUTE, TENANT_EXPORT_CSV_ROUTE})
    @DisplayName("given the export route, should describe a CSV file as its 200 answer")
    void given_exportRoute_should_describeCsvFileAnswer(String route) throws Exception {
      // Arrange
      String schema =
          "$.paths['" + route + "'].post.responses['200'].content['" + TEXT_CSV + "'].schema";

      // Act
      MockHttpServletResponse response = mvc.perform(get(apiDocsPath)).andReturn().getResponse();

      // Assert
      assertThat(response.getStatus()).as("status of the description").isEqualTo(200);
      String description = response.getContentAsString();
      assertThatJson(description)
          .inPath(schema + ".type")
          .as("type of the CSV answer")
          .isEqualTo("string");
      assertThatJson(description)
          .inPath(schema + ".format")
          .as("format of the CSV answer")
          .isEqualTo("binary");
    }

    @ParameterizedTest(name = "of the route {0}")
    @ValueSource(strings = {EXPORT_CSV_ROUTE, TENANT_EXPORT_CSV_ROUTE})
    @DisplayName("given the export route, should describe its 403 answer as JSON and as plain text")
    void given_exportRoute_should_describeRefusalAsJsonAndText(String route) throws Exception {
      // Arrange
      String refusal = "$.paths['" + route + "'].post.responses['403'].content";

      // Act
      MockHttpServletResponse response = mvc.perform(get(apiDocsPath)).andReturn().getResponse();

      // Assert
      assertThat(response.getStatus()).as("status of the description").isEqualTo(200);
      String description = response.getContentAsString();
      assertThatJson(description)
          .inPath(refusal + "['" + MediaType.APPLICATION_JSON_VALUE + "'].schema['$ref']")
          .as("schema of the JSON refusal")
          .isString()
          .endsWith("/ErrorMessage");
      assertThatJson(description)
          .inPath(refusal + "['" + MediaType.TEXT_PLAIN_VALUE + "'].schema.type")
          .as("type of the plain text refusal")
          .isEqualTo("string");
    }
  }

  // -- HELPERS --

  // Another tenant the caller is not a member of.
  private String arrangeTenantOfOthers() {
    return tenantComposer
        .forTenant(TenantFixture.getTenant("export-negotiation-c-" + UUID.randomUUID()))
        .persist()
        .get()
        .getId();
  }

  // The plain route is scoped by the header, the other export routes by their path.
  private MockHttpServletResponse postToTenant(
      ExportRoute route, String tenantId, List<String> acceptFields) {
    return route == ExportRoute.PLAIN
        ? post(route.uri, tenantId, acceptFields)
        : send(MockMvcRequestBuilders.post(route.uri, tenantId), acceptFields);
  }

  private MockHttpServletResponse post(String uri, String tenantIds, List<String> acceptFields) {
    return send(
        MockMvcRequestBuilders.post(uri).header(TENANT_IDS_HEADER, tenantIds), acceptFields);
  }

  private MockHttpServletResponse send(
      MockHttpServletRequestBuilder request, List<String> acceptFields) {
    request
        .param("csvType", CsvType.ENDPOINTS.name())
        .contentType(MediaType.APPLICATION_JSON)
        .content(asJsonString(new SearchPaginationInput()))
        .with(csrf());
    acceptFields.forEach(field -> request.header(HttpHeaders.ACCEPT, field));
    try {
      return mvc.perform(request).andReturn().getResponse();
    } catch (Exception e) {
      return fail("the refusal is answered by the exception handlers, not thrown", e);
    }
  }

  // The caller holds the asset search right in the default tenant and is a bare member of another.
  private String arrangeTwoTenantScope() {
    tenantHelper.grantCapabilitiesInTenant(
        Tenant.DEFAULT_TENANT_UUID, Set.of(Capability.ACCESS_ASSETS));
    Tenant otherTenant =
        tenantComposer
            .forTenant(TenantFixture.getTenant("export-negotiation-b-" + UUID.randomUUID()))
            .persist()
            .get();
    tenantHelper.attachCurrentUserToTenant(otherTenant.getId());
    testUserHolder.refreshSecurityContext();
    return Tenant.DEFAULT_TENANT_UUID + "," + otherTenant.getId();
  }
}
