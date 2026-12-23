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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.rest.exception.TenantScopeForbiddenException;
import io.openaev.rest.mapper.MapperApi;
import io.openaev.utils.CsvType;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.tenants.TenantComposer;
import io.openaev.utils.fixtures.tenants.TenantFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/** A refused endpoint export answers 403 with a JSON body, for a client that lists CSV only too. */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Format of a refused endpoint export")
class ForbiddenAnswerFormatTest extends IntegrationTest {

  private static final String EXPORT_CSV_ROUTE = MapperApi.MAPPER_URI + MapperApi.EXPORT_CSV_URI;
  private static final String TENANT_EXPORT_CSV_ROUTE =
      MapperApi.TENANT_MAPPER_URI + MapperApi.EXPORT_CSV_URI;
  private static final String CLASS_NAME = "io.openaev.rest.helper.ForbiddenAnswerFormatTest";
  private static final String TEXT_CSV = "text/csv";
  private static final String NO_ACCEPT_HEADER = "";
  // The Accept header axios sends by default, so the one of the frontend.
  private static final String FRONTEND_ACCEPT = "application/json, text/plain, */*";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantComposer tenantComposer;

  /** Why the export is refused, with the message of the answer. */
  enum Refusal {
    RIGHT_MISSING_IN_ONE_TENANT(TenantScopeForbiddenException.MESSAGE),
    RIGHT_MISSING_IN_EVERY_TENANT(HttpStatus.FORBIDDEN.getReasonPhrase()),
    NOT_A_MEMBER(TENANT_ACCESS_DENIED);

    private final String message;

    Refusal(String message) {
      this.message = message;
    }
  }

  @BeforeEach
  void resetComposers() {
    tenantComposer.reset();
  }

  static Stream<Arguments> refusalsByAcceptHeader() {
    return Stream.of(Refusal.values())
        .flatMap(
            refusal ->
                Stream.of(
                        NO_ACCEPT_HEADER,
                        MediaType.ALL_VALUE,
                        MediaType.APPLICATION_JSON_VALUE,
                        TEXT_CSV,
                        FRONTEND_ACCEPT)
                    .map(accept -> Arguments.of(refusal, accept)));
  }

  @Nested
  @DisplayName("Answer")
  class Answer {

    @ParameterizedTest(name = "{0} accepting \"{1}\"")
    @MethodSource(CLASS_NAME + "#refusalsByAcceptHeader")
    @DisplayName("given a refused export, should answer the message in JSON")
    void given_refusedExport_should_answerMessageInJson(Refusal refusal, String accept)
        throws Exception {
      // Arrange
      String tenantIds = arrangeRefusedScope(refusal);

      // Act
      MockHttpServletResponse response = exportEndpoints(tenantIds, accept);

      // Assert
      assertThat(response.getStatus()).as("status of the export").isEqualTo(403);
      assertThat(response.getContentType())
          .as("media type of the refusal")
          .isEqualTo(MediaType.APPLICATION_JSON_VALUE);
      assertThatJson(response.getContentAsString()).node("message").isEqualTo(refusal.message);
    }
  }

  @Nested
  @DisplayName("Description")
  class Description {

    @Value("${springdoc.api-docs.path:/v3/api-docs}")
    private String apiDocsPath;

    @ParameterizedTest(name = "of the route {0}")
    @ValueSource(strings = {EXPORT_CSV_ROUTE, TENANT_EXPORT_CSV_ROUTE})
    @DisplayName("given the export route, should describe its CSV file and its JSON refusal")
    void given_exportRoute_should_describeCsvFileAndJsonRefusal(String route) throws Exception {
      // Arrange
      String responses = "$.paths['" + route + "'].post.responses";

      // Act
      MockHttpServletResponse response = mvc.perform(get(apiDocsPath)).andReturn().getResponse();

      // Assert
      assertThat(response.getStatus()).as("status of the description").isEqualTo(200);
      String description = response.getContentAsString();
      assertThatJson(description)
          .inPath(responses + "['200'].content['" + TEXT_CSV + "'].schema")
          .isEqualTo("{type: 'string', format: 'binary'}");
      assertThatJson(description)
          .inPath(responses + "['403'].content['application/json'].schema['$ref']")
          .isString()
          .endsWith("/ErrorMessage");
    }
  }

  // -- HELPERS --

  /** Returns the tenants the request names, whose export the caller is refused. */
  private String arrangeRefusedScope(Refusal refusal) {
    String otherTenantId =
        tenantComposer
            .forTenant(TenantFixture.getTenant("export-format-" + UUID.randomUUID()))
            .persist()
            .get()
            .getId();
    if (refusal == Refusal.NOT_A_MEMBER) {
      return otherTenantId;
    }
    tenantHelper.attachCurrentUserToTenant(otherTenantId);
    tenantHelper.grantCapabilitiesInTenant(
        Tenant.DEFAULT_TENANT_UUID, Set.of(Capability.ACCESS_ASSETS));
    testUserHolder.refreshSecurityContext();
    return refusal == Refusal.RIGHT_MISSING_IN_EVERY_TENANT
        ? otherTenantId
        : Tenant.DEFAULT_TENANT_UUID + "," + otherTenantId;
  }

  private MockHttpServletResponse exportEndpoints(String tenantIds, String accept) {
    MockHttpServletRequestBuilder request =
        post(EXPORT_CSV_ROUTE)
            .header(TENANT_IDS_HEADER, tenantIds)
            .param("csvType", CsvType.ENDPOINTS.name())
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(new SearchPaginationInput()))
            .with(csrf());
    if (!NO_ACCEPT_HEADER.equals(accept)) {
      request.header(HttpHeaders.ACCEPT, accept);
    }
    try {
      return mvc.perform(request).andReturn().getResponse();
    } catch (Exception e) {
      return fail("the refusal is answered by the exception handlers, not thrown", e);
    }
  }
}
