package io.openaev.rest.exercise;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.expectation.ExpectationApi.EXPECTATIONS_URI;
import static io.openaev.rest.expectation.ExpectationApi.INJECTS_EXPECTATIONS_URI;
import static io.openaev.rest.lessons_template.LessonsTemplateApi.LESSON_TEMPLATE_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.openaev.database.model.Capability;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.TenantSingleScopeRequiredException;
import io.openaev.service.InjectExpectationService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * A short write route, one that names no tenant in its path, finds the child row it writes through
 * its parent, and finds that parent in the one tenant of the request. The caller of these tests
 * writes in the default tenant and only reads in tenant B, and sends no {@code X-Tenant-Ids}: the
 * request is scoped to the default tenant, so a child of tenant B is refused even when its id is
 * named, alone or under a parent of the default tenant. A header naming several tenants is refused.
 *
 * <p>The rows come from raw JDBC, committed in their own tenant, and the state after the request is
 * read with raw JDBC too.
 */
@DisplayName("Short write routes pair the child with a parent of the request's tenant")
class ShortWriteRoutesParentPairingTest extends ByIdRequestScopeTestBase {

  private static final String ORIGINAL = "original";
  private static final String CATEGORY_BODY =
      "{\"lessons_template_category_name\":\"changed\",\"lessons_template_category_order\":1}";
  private static final String QUESTION_BODY =
      "{\"lessons_template_question_content\":\"changed\",\"lessons_template_question_order\":1}";

  @Autowired private JdbcTemplate jdbc;
  @Autowired private TenantIsolationTestHelper helper;
  @Autowired private InjectExpectationService injectExpectationService;

  private final List<String> seededTemplates = new ArrayList<>();
  private final List<String> seededInjects = new ArrayList<>();
  private final List<String> seededCollectors = new ArrayList<>();
  private final List<String> seededAssets = new ArrayList<>();

  @BeforeEach
  void readOnlyInTenantB() {
    helper.grantCapabilitiesInTenant(
        memberTenant, Set.of(Capability.ACCESS_LESSONS_LEARNED, Capability.ACCESS_ASSESSMENT));
  }

  @AfterEach
  void removeSeededRows() {
    seededInjects.forEach(
        id -> {
          jdbc.update("DELETE FROM injects_expectations WHERE inject_id = ?", id);
          jdbc.update("DELETE FROM injects WHERE inject_id = ?", id);
        });
    seededAssets.forEach(id -> jdbc.update("DELETE FROM assets WHERE asset_id = ?", id));
    seededCollectors.forEach(
        id -> jdbc.update("DELETE FROM collectors WHERE collector_id = ?", id));
    seededTemplates.forEach(
        id -> {
          jdbc.update(
              "DELETE FROM lessons_template_questions WHERE lessons_template_question_category IN"
                  + " (SELECT lessons_template_category_id FROM lessons_template_categories"
                  + " WHERE lessons_template_category_template = ?)",
              id);
          jdbc.update(
              "DELETE FROM lessons_template_categories WHERE lessons_template_category_template = ?",
              id);
          jdbc.update("DELETE FROM lessons_templates WHERE lessons_template_id = ?", id);
        });
    seededTemplates.clear();
    seededInjects.clear();
    seededCollectors.clear();
    seededAssets.clear();
  }

  // -- LESSONS TEMPLATES --

  /** A template of each tenant, a category of each, and a question of the category of B. */
  record Templates(
      String templateOfDefault,
      String categoryOfDefault,
      String templateOfB,
      String categoryOfB,
      String questionOfB) {}

  /** A write on the lessons templates, and what proves that it left the row of B unchanged. */
  record TemplateWrite(
      String name,
      String method,
      Function<Templates, String> path,
      String body,
      Function<Templates, String> rowOfB) {

    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<TemplateWrite> templateWrites() {
    String categories = "/lessons_template_categories/";
    String questions = "/lessons_template_questions";
    return Stream.of(
        new TemplateWrite(
            "update a category of B under a template of the default tenant",
            "PUT",
            t -> LESSON_TEMPLATE_URI + "/" + t.templateOfDefault() + categories + t.categoryOfB(),
            CATEGORY_BODY,
            t -> "category:" + t.categoryOfB()),
        new TemplateWrite(
            "delete a category of B under a template of the default tenant",
            "DELETE",
            t -> LESSON_TEMPLATE_URI + "/" + t.templateOfDefault() + categories + t.categoryOfB(),
            null,
            t -> "category:" + t.categoryOfB()),
        new TemplateWrite(
            "create a question in a category of B under a template of the default tenant",
            "POST",
            t ->
                LESSON_TEMPLATE_URI
                    + "/"
                    + t.templateOfDefault()
                    + categories
                    + t.categoryOfB()
                    + questions,
            QUESTION_BODY,
            t -> "questions:" + t.categoryOfB()),
        new TemplateWrite(
            "update a question of B under a category of the default tenant",
            "PUT",
            t ->
                LESSON_TEMPLATE_URI
                    + "/"
                    + t.templateOfDefault()
                    + categories
                    + t.categoryOfDefault()
                    + questions
                    + "/"
                    + t.questionOfB(),
            QUESTION_BODY,
            t -> "question:" + t.questionOfB()),
        new TemplateWrite(
            "delete a question of B under a category of the default tenant",
            "DELETE",
            t ->
                LESSON_TEMPLATE_URI
                    + "/"
                    + t.templateOfDefault()
                    + categories
                    + t.categoryOfDefault()
                    + questions
                    + "/"
                    + t.questionOfB(),
            null,
            t -> "question:" + t.questionOfB()),
        new TemplateWrite(
            "update a category under a template of B",
            "PUT",
            t -> LESSON_TEMPLATE_URI + "/" + t.templateOfB() + categories + t.categoryOfB(),
            CATEGORY_BODY,
            t -> "category:" + t.categoryOfB()));
  }

  @Nested
  @DisplayName("Lessons templates")
  class LessonsTemplates {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.exercise.ShortWriteRoutesParentPairingTest#templateWrites")
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_LESSONS_LEARNED},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "given a caller who writes in the default tenant only and no header, should refuse and"
            + " leave the row of B unchanged")
    void given_childOfB_should_refuseAndLeaveItUnchanged(TemplateWrite write) throws Exception {
      // Arrange
      Templates templates = seedTemplates();
      String before = stateOf(write.rowOfB().apply(templates));

      // Act
      int status = send(write, templates);

      // Assert
      assertThat(status).isEqualTo(404);
      assertThat(stateOf(write.rowOfB().apply(templates))).isEqualTo(before);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_LESSONS_LEARNED},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "given a category of a template of the default tenant and no header, should update it")
    void given_categoryOfDefaultTemplate_should_update() throws Exception {
      // Arrange
      Templates templates = seedTemplates();

      // Act
      int status =
          perform(
                  put(LESSON_TEMPLATE_URI
                          + "/"
                          + templates.templateOfDefault()
                          + "/lessons_template_categories/"
                          + templates.categoryOfDefault())
                      .content(CATEGORY_BODY))
              .getStatus();

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(stateOf("category:" + templates.categoryOfDefault())).isEqualTo("changed");
    }

    private int send(TemplateWrite write, Templates templates) throws Exception {
      String path = write.path().apply(templates);
      MockHttpServletRequestBuilder request =
          switch (write.method()) {
            case "POST" -> post(path);
            case "PUT" -> put(path);
            default -> delete(path);
          };
      if (write.body() != null) {
        request.content(write.body());
      }
      return perform(request).getStatus();
    }
  }

  private Templates seedTemplates() {
    String templateOfDefault = seedTemplate(DEFAULT_TENANT);
    String categoryOfDefault = seedCategory(templateOfDefault);
    String templateOfB = seedTemplate(memberTenant);
    String categoryOfB = seedCategory(templateOfB);
    String questionOfB = seedQuestion(categoryOfB);
    return new Templates(
        templateOfDefault, categoryOfDefault, templateOfB, categoryOfB, questionOfB);
  }

  private String seedTemplate(String tenantId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO lessons_templates (lessons_template_id, lessons_template_created_at,"
            + " lessons_template_updated_at, lessons_template_name, tenant_id)"
            + " VALUES (?, now(), now(), ?, ?)",
        id,
        "pairing-template-" + id,
        tenantId);
    seededTemplates.add(id);
    return id;
  }

  private String seedCategory(String templateId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO lessons_template_categories (lessons_template_category_id,"
            + " lessons_template_category_template, lessons_template_category_created_at,"
            + " lessons_template_category_updated_at, lessons_template_category_name,"
            + " lessons_template_category_order) VALUES (?, ?, now(), now(), ?, 1)",
        id,
        templateId,
        ORIGINAL);
    return id;
  }

  private String seedQuestion(String categoryId) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO lessons_template_questions (lessons_template_question_id,"
            + " lessons_template_question_category, lessons_template_question_created_at,"
            + " lessons_template_question_updated_at, lessons_template_question_content,"
            + " lessons_template_question_order) VALUES (?, ?, now(), now(), ?, 1)",
        id,
        categoryId,
        ORIGINAL);
    return id;
  }

  /** The stored state of a row: its name or content, its absence, or the count of its questions. */
  private String stateOf(String row) {
    String[] kind = row.split(":", 2);
    return switch (kind[0]) {
      case "category" ->
          jdbc
              .queryForList(
                  "SELECT lessons_template_category_name FROM lessons_template_categories"
                      + " WHERE lessons_template_category_id = ?",
                  String.class,
                  kind[1])
              .stream()
              .findFirst()
              .orElse("absent");
      case "question" ->
          jdbc
              .queryForList(
                  "SELECT lessons_template_question_content FROM lessons_template_questions"
                      + " WHERE lessons_template_question_id = ?",
                  String.class,
                  kind[1])
              .stream()
              .findFirst()
              .orElse("absent");
      default ->
          String.valueOf(
              jdbc.queryForObject(
                  "SELECT count(*) FROM lessons_template_questions"
                      + " WHERE lessons_template_question_category = ?",
                  Integer.class,
                  kind[1]));
    };
  }

  // -- EXPECTATIONS --

  /** A write on an expectation of an inject of B, by a collector of the default tenant. */
  record ExpectationWrite(
      String name,
      String type,
      Function<SeededExpectation, MockHttpServletRequestBuilder> request) {

    @Override
    public String toString() {
      return name;
    }
  }

  record SeededExpectation(String expectationId, String collectorId) {}

  static Stream<ExpectationWrite> expectationWrites() {
    return Stream.of(
        new ExpectationWrite(
            "update from the UI",
            "MANUAL",
            seeded ->
                put(EXPECTATIONS_URI + "/" + seeded.expectationId())
                    .content(
                        "{\"source_id\":\"source\",\"source_type\":\"manual\","
                            + "\"source_name\":\"source\",\"expectation_score\":100.0}")),
        new ExpectationWrite(
            "delete a result",
            "MANUAL",
            seeded -> put(EXPECTATIONS_URI + "/" + seeded.expectationId() + "/source/delete")),
        new ExpectationWrite(
            "update from a collector",
            "DETECTION",
            seeded ->
                put(INJECTS_EXPECTATIONS_URI + "/" + seeded.expectationId())
                    .content(
                        "{\"collector_id\":\"" + seeded.collectorId() + "\",\"is_success\":true}")),
        new ExpectationWrite(
            "bulk update from a collector",
            "DETECTION",
            seeded ->
                put(INJECTS_EXPECTATIONS_URI + "/bulk")
                    .content(
                        "{\"inputs\":{\""
                            + seeded.expectationId()
                            + "\":{\"collector_id\":\""
                            + seeded.collectorId()
                            + "\",\"is_success\":true}}}")));
  }

  @Nested
  @DisplayName("Inject expectations")
  class InjectExpectations {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.exercise.ShortWriteRoutesParentPairingTest#expectationWrites")
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "given an expectation of an inject of B and a caller who writes in the default tenant only"
            + " and sends no header, should not find it and write no result")
    void given_expectationOfInjectOfB_should_notFindIt(ExpectationWrite write) throws Exception {
      // Arrange
      SeededExpectation seeded = seedExpectation(memberTenant, DEFAULT_TENANT, write.type());

      // Act
      MockHttpServletResponse response = perform(write.request().apply(seeded));
      int status = response.getStatus();

      // Assert
      assertThat(status).as(response.getContentAsString()).isEqualTo(404);
      assertThat(resultCount(seeded)).isZero();
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName("given only unknown ids in a bulk update, should answer not found")
    void given_onlyUnknownIdsInBulk_should_answerNotFound() throws Exception {
      // Arrange
      SeededExpectation seeded = seedExpectation(DEFAULT_TENANT, DEFAULT_TENANT, "DETECTION");
      String unknownId = UUID.randomUUID().toString();

      // Act
      int status =
          perform(
                  put(INJECTS_EXPECTATIONS_URI + "/bulk")
                      .content(
                          "{\"inputs\":{\""
                              + unknownId
                              + "\":{\"collector_id\":\""
                              + seeded.collectorId()
                              + "\",\"is_success\":true}}}"))
              .getStatus();

      // Assert
      assertThat(status).isEqualTo(404);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName("given a scope of the default tenant, should not find an expectation of B")
    void given_scopeOfDefaultTenant_should_notFindExpectationOfB() {
      // Arrange
      SeededExpectation ofB = seedExpectation(memberTenant, DEFAULT_TENANT, "MANUAL");

      // Act
      Throwable thrown =
          catchThrowable(
              () ->
                  inTenantScope(
                      DEFAULT_TENANT,
                      () -> injectExpectationService.findInjectExpectation(ofB.expectationId())));

      // Assert
      assertThat(thrown).isInstanceOf(ElementNotFoundException.class);
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName("given a scope of B, should find an expectation of B")
    void given_scopeOfB_should_findExpectationOfB() {
      // Arrange
      SeededExpectation ofB = seedExpectation(memberTenant, DEFAULT_TENANT, "MANUAL");

      // Act
      String found =
          inTenantScope(
              memberTenant,
              () -> injectExpectationService.findInjectExpectation(ofB.expectationId()).getId());

      // Assert
      assertThat(found).isEqualTo(ofB.expectationId());
    }

    @Test
    @WithMockUser(
        withCapabilities = {Capability.MANAGE_ASSESSMENT},
        autoJoinDefaultTenant = true)
    @DisplayName(
        "given an expectation of an inject of the default tenant and no header, should answer it")
    void given_expectationOfInjectOfDefaultTenant_should_answerIt() throws Exception {
      // Arrange
      SeededExpectation seeded = seedExpectation(DEFAULT_TENANT, DEFAULT_TENANT, "DETECTION");

      // Act
      int status = perform(expectationWrites().toList().get(2).request().apply(seeded)).getStatus();

      // Assert
      assertThat(status).isEqualTo(200);
      assertThat(resultCount(seeded)).isPositive();
    }
  }

  /**
   * An expectation of an inject of {@code injectTenantId}. A technical one answers on an asset of
   * the collector's tenant, so the inject is the only row of another tenant it reaches.
   */
  private SeededExpectation seedExpectation(
      String injectTenantId, String collectorTenantId, String type) {
    String injectId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects (inject_id, tenant_id, inject_title, inject_all_teams,"
            + " inject_enabled, inject_depends_duration) VALUES (?, ?, ?, false, true, 0)",
        injectId,
        injectTenantId,
        "pairing-inject-" + injectId);
    seededInjects.add(injectId);
    String assetId = null;
    if ("DETECTION".equals(type)) {
      assetId = UUID.randomUUID().toString();
      jdbc.update(
          "INSERT INTO assets (asset_id, asset_name, asset_type, asset_created_at, asset_updated_at,"
              + " tenant_id, asset_hostname, endpoint_platform, endpoint_arch)"
              + " VALUES (?, ?, 'Endpoint', now(), now(), ?, ?, 'Linux', 'x86_64')",
          assetId,
          "pairing-endpoint-" + assetId,
          collectorTenantId,
          "pairing-endpoint-" + assetId);
      seededAssets.add(assetId);
    }
    String collectorId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO collectors (collector_id, collector_name, collector_type, collector_period,"
            + " tenant_id, collector_supported_expectation_types)"
            + " VALUES (?, ?, 'pairing', 60, ?, ARRAY['DETECTION'])",
        collectorId,
        "pairing-collector-" + collectorId,
        collectorTenantId);
    seededCollectors.add(collectorId);
    String expectationId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects_expectations (inject_expectation_id, inject_id,"
            + " inject_expectation_type, inject_expiration_time, asset_id,"
            + " inject_expectation_created_at, inject_expectation_updated_at)"
            + " VALUES (?, ?, ?, 3600, ?, now(), now())",
        expectationId,
        injectId,
        type,
        assetId);
    return new SeededExpectation(expectationId, collectorId);
  }

  private int resultCount(SeededExpectation seeded) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM inject_expectation_results"
            + " WHERE inject_expectation_result_inject_expectation_id = ?",
        Integer.class,
        seeded.expectationId());
  }

  // -- ONE TENANT --

  @Nested
  @DisplayName("A header naming several tenants")
  class HeaderNamingSeveralTenants {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.exercise.ShortWriteRoutesParentPairingTest#oneTenantRoutes")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given a header naming two tenants of the caller, should refuse the write")
    void given_headerNamingTwoTenants_should_refuse(String route, String path, String body)
        throws Exception {
      // Arrange
      String simulationId = seedSimulation(DEFAULT_TENANT);
      MockHttpServletRequestBuilder request =
          post(path.replace("{id}", simulationId))
              .content(body)
              .header(TENANT_IDS_HEADER, DEFAULT_TENANT + "," + memberTenant);

      // Act
      MockHttpServletResponse response = perform(request);

      // Assert
      assertThat(response.getStatus()).isEqualTo(400);
      assertThat(JsonPath.<String>read(response.getContentAsString(), "$.message"))
          .isEqualTo(TenantSingleScopeRequiredException.CODE);
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given a header naming one tenant of the caller, should write in that tenant")
    void given_headerNamingOneTenant_should_write() throws Exception {
      // Arrange
      String simulationId = seedSimulation(memberTenant);

      // Act
      MockHttpServletResponse response =
          perform(
              post(EXERCISE_URI + "/" + simulationId + "/objectives")
                  .content("{\"objective_title\":\"objective\",\"objective_priority\":1}")
                  .header(TENANT_IDS_HEADER, memberTenant));

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
    }
  }

  static Stream<Arguments> oneTenantRoutes() {
    return Stream.of(
        Arguments.of(
            "objective of a simulation",
            EXERCISE_URI + "/{id}/objectives",
            "{\"objective_title\":\"objective\",\"objective_priority\":1}"),
        Arguments.of(
            "log of a simulation",
            EXERCISE_URI + "/{id}/logs",
            "{\"log_title\":\"log\",\"log_content\":\"content\",\"log_tags\":[]}"));
  }

  private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(
            request
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andReturn()
        .getResponse();
  }
}
