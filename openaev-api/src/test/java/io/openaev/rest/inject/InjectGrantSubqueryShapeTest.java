package io.openaev.rest.inject;

import static io.openaev.rest.inject.InjectApi.INJECT_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static io.openaev.utils.fixtures.ScenarioFixture.createDefaultCrisisScenario;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Group;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.GrantRepository;
import io.openaev.database.repository.GroupRepository;
import io.openaev.rest.inject.form.InjectExportFromSearchRequestInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.TenantGroupFixture;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * The inject filter of a caller that is granted on the scenario or simulation of the injects it
 * reads (the bulk selection, the export). A grant counts in the tenant of the group that holds it,
 * and the database evaluates the grant lookups once per statement: none of them refers to the
 * inject row it filters, which would make it run once per inject.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser
@DisplayName("Grant lookups of the inject filter")
class InjectGrantSubqueryShapeTest extends IntegrationTest {

  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";
  private static final Pattern INJECT_ALIAS = Pattern.compile("(?i)\\bfrom\\s+injects\\s+(\\w+)");

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private GroupRepository groupRepository;
  @Autowired private GrantRepository grantRepository;

  private final Logger sqlLogger = (Logger) LoggerFactory.getLogger("org.hibernate.SQL");
  private final ListAppender<ILoggingEvent> statements = new ListAppender<>();
  private Level levelBefore;
  private String tenantB;

  @BeforeEach
  void setUp() throws Exception {
    scenarioComposer.reset();
    injectComposer.reset();
    tenantHelper.createTenantWithCurrentUser("grant-shape-a");
    tenantB = tenantHelper.createTenantWithCurrentUser("grant-shape-b").getId();
    levelBefore = sqlLogger.getLevel();
    sqlLogger.setLevel(Level.DEBUG);
    statements.start();
    sqlLogger.addAppender(statements);
  }

  @AfterEach
  void tearDown() {
    sqlLogger.detachAppender(statements);
    sqlLogger.setLevel(levelBefore);
    TenantContext.clearCurrentTenant();
  }

  @Test
  @DisplayName("given a grant-only caller on a bulk selection, should look the grants up once")
  void given_grantOnlyCaller_should_lookTheGrantsUpOncePerStatement() throws Exception {
    // Arrange
    Inject inject = InjectFixture.getInjectWithoutContract();
    inject.setTenant(new Tenant(tenantB));
    var scenario = createDefaultCrisisScenario();
    scenario.setTenant(new Tenant(tenantB));
    String scenarioId =
        scenarioComposer
            .forScenario(scenario)
            .withInject(injectComposer.forInject(inject))
            .persist()
            .get()
            .getId();
    grantObserverThroughGroupOf(tenantB, scenarioId);
    TenantContext.clearCurrentTenant();
    InjectExportFromSearchRequestInput input = new InjectExportFromSearchRequestInput();
    input.setSimulationOrScenarioId(scenarioId);
    input.setSearchPaginationInput(PaginationFixture.getDefault().build());
    statements.list.clear();

    // Act
    mvc.perform(
            post(INJECT_URI + "/search/export")
                .header(TENANT_IDS_HEADER, tenantB)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .with(csrf()))
        .andExpect(status().isOk());

    // Assert
    List<String> grantFilters =
        statements.list.stream()
            .map(ILoggingEvent::getFormattedMessage)
            .filter(sql -> sql.toLowerCase(Locale.ROOT).contains("from injects"))
            .filter(sql -> sql.toLowerCase(Locale.ROOT).contains("from grants"))
            .toList();
    assertThat(grantFilters).as("the statement that filters the injects by grant").isNotEmpty();
    for (String sql : grantFilters) {
      List<String> grantSubqueries = grantSubqueries(sql);
      assertThat(grantSubqueries).as("grant lookups in %s", sql).isNotEmpty();
      assertThat(grantSubqueries)
          .as("grant lookups that refer to the inject row, in %s", sql)
          .noneMatch(subquery -> subquery.contains(outerAlias(sql) + "."));
    }
  }

  // -- HELPERS --

  /** The alias of the injects table in the outer query of {@code sql}. */
  private static String outerAlias(String sql) {
    Matcher alias = INJECT_ALIAS.matcher(sql);
    assertThat(alias.find()).as("the injects table is read in %s", sql).isTrue();
    return alias.group(1).toLowerCase(Locale.ROOT);
  }

  /** The parenthesised subqueries of {@code sql} that read the grants table, in lower case. */
  private static List<String> grantSubqueries(String sql) {
    String lower = sql.toLowerCase(Locale.ROOT);
    List<String> subqueries = new ArrayList<>();
    for (int open = lower.indexOf("(select");
        open >= 0;
        open = lower.indexOf("(select", open + 1)) {
      int depth = 0;
      for (int i = open; i < lower.length(); i++) {
        char c = lower.charAt(i);
        depth += c == '(' ? 1 : c == ')' ? -1 : 0;
        if (depth == 0) {
          String subquery = lower.substring(open, i + 1);
          if (subquery.contains("from grants")) {
            subqueries.add(subquery);
          }
          break;
        }
      }
    }
    return subqueries;
  }

  private void grantObserverThroughGroupOf(String tenantId, String scenarioId) {
    Group group = TenantGroupFixture.getGroup("grant-shape-" + UUID.randomUUID());
    group.setTenant(new Tenant(tenantId));
    group.setUsers(new ArrayList<>(List.of(testUserHolder.get())));
    Group saved = groupRepository.save(group);
    Grant grant =
        grantRepository.save(
            Grant.of(
                Grant.GRANT_TYPE.OBSERVER, saved, scenarioId, Grant.GRANT_RESOURCE_TYPE.SCENARIO));
    saved.getGrants().add(grant);
    groupRepository.save(saved);
    entityManager.flush();
    entityManager.clear();
  }
}
