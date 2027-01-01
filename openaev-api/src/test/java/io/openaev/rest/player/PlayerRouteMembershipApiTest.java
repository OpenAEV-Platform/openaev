package io.openaev.rest.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Channel;
import io.openaev.database.model.Grant.GRANT_RESOURCE_TYPE;
import io.openaev.database.model.Grant.GRANT_TYPE;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ChannelRepository;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RowTenantScope;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule enforced by the player routes of channels, challenges and the player page: a classically
 * authenticated caller is served a simulation (or a scenario) when it is a player of it, may read
 * it as the observer routes decide (a read grant, observer or launcher, the read capability or an
 * administrator); any other caller is refused with a 403 and the page is not shown. The same rule
 * applies to the player documents of a simulation and of a scenario.
 */
@Transactional
@WithMockUser(autoJoinDefaultTenant = true)
@DisplayName("Player routes serve a simulation or a scenario to its members only")
class PlayerRouteMembershipApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private ChannelRepository channelRepository;
  @Autowired private DocumentRepository documentRepository;

  private String simulation;
  private String scenario;
  private String otherSimulation;
  private String otherScenario;
  private String channel;
  private String challenge;
  private String document;
  private String team;
  private String otherUser;
  private String otherUserExpectation;
  private String caller;

  /** One player route: path below the prefix, body of a POST, the resource it names, a marker. */
  record PlayerRoute(String name, String path, String body, boolean ofScenario, String marker) {
    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<PlayerRoute> routesAndUrlForms() {
    Stream<PlayerRoute> routes =
        Stream.of(
            new PlayerRoute(
                "channel of a simulation",
                "/player/channels/{target}/{channel}",
                null,
                false,
                "channel_exercise"),
            new PlayerRoute(
                "channel of a scenario",
                "/player/channels/{target}/{channel}",
                null,
                true,
                "channel_scenario"),
            new PlayerRoute(
                "challenges", "/player/simulations/{target}/challenges", null, false, "{target}"),
            new PlayerRoute(
                "challenge validation",
                "/player/challenges/{target}/{challenge}/validate",
                "{\"challenge_value\":\"wrong\"}",
                false,
                "{target}"),
            new PlayerRoute("player page", "/player/exercises/{target}", null, false, "{target}"),
            new PlayerRoute(
                "simulation documents",
                "/player/simulations/{target}/documents",
                null,
                false,
                "{document}"),
            new PlayerRoute("documents", "/player/{target}/documents", null, false, "{document}"),
            new PlayerRoute(
                "scenario documents",
                "/player/scenarios/{target}/documents",
                null,
                true,
                "{document}"),
            new PlayerRoute(
                "documents of a scenario", "/player/{target}/documents", null, true, "{document}"));
    return routes.flatMap(
        r ->
            Stream.of(
                r,
                new PlayerRoute(
                    r.name() + " (tenant path)",
                    "/tenants/" + Tenant.DEFAULT_TENANT_UUID + r.path(),
                    r.body(),
                    r.ofScenario(),
                    r.marker())));
  }

  @BeforeEach
  void seedASimulationAndAScenarioWithoutMembers() {
    caller = testUserHolder.get().getId();
    simulation = insert("exercises", "exercise_id", "exercise_name");
    scenario = insert("scenarios", "scenario_id", "scenario_name");
    otherSimulation = insert("exercises", "exercise_id", "exercise_name");
    otherScenario = insert("scenarios", "scenario_id", "scenario_name");
    channel = insert("channels", "channel_id", "channel_name");
    update("UPDATE channels SET channel_type = 'newsletter' WHERE channel_id = :id", "id", channel);
    challenge = insert("challenges", "challenge_id", "challenge_name");
    team = insert("teams", "team_id", "team_name");
    document = seedDocumentOfBothParents();
    useTheDocumentAsTheChannelLogo(Tenant.DEFAULT_TENANT_UUID, channel, document);
    otherUser = seedOtherUserWithAnExpectation();
  }

  @Nested
  @DisplayName("a caller who is not a player, holds no read grant and is not an administrator")
  class NonMember {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.player.PlayerRouteMembershipApiTest#routesAndUrlForms")
    @DisplayName("given a non member, when a player route is called, then it is refused")
    void given_nonMember_should_beRefused(PlayerRoute route) throws Exception {
      // Arrange
      long attempts = countRows("challenge_attempts");
      String expectation = expectationRow(otherUserExpectation);

      // Act
      MockHttpServletResponse response = call(route);
      MockHttpServletResponse naming = call(route, "?userId=" + otherUser);
      grantToCaller(
          GRANT_TYPE.OBSERVER,
          route.ofScenario(),
          route.ofScenario() ? otherScenario : otherSimulation);
      MockHttpServletResponse withGrantElsewhere = call(route);

      // Assert
      assertThat(response.getStatus()).as(route.name()).isEqualTo(403);
      assertThat(response.getContentAsString()).doesNotContain(fill(route.marker(), route));
      assertThat(naming.getStatus()).as(route.name() + " naming a player").isEqualTo(403);
      assertThat(naming.getContentAsString()).doesNotContain(fill(route.marker(), route));
      assertThat(withGrantElsewhere.getStatus())
          .as(route.name() + " grant elsewhere")
          .isEqualTo(403);
      assertThat(withGrantElsewhere.getContentAsString())
          .doesNotContain(fill(route.marker(), route));
      assertThat(countRows("challenge_attempts")).as(route.name() + " rows").isEqualTo(attempts);
      assertThat(expectationRow(otherUserExpectation)).as(route.name()).isEqualTo(expectation);
    }
  }

  @Nested
  @DisplayName("the same caller on a resource it may reach")
  class Member {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.player.PlayerRouteMembershipApiTest#routesAndUrlForms")
    @DisplayName("given a player of the resource, when a player route is called, then it is served")
    void given_player_should_beServed(PlayerRoute route) throws Exception {
      // Arrange
      seedCallerAsPlayer();
      seedChallengeExpectation(caller);
      long attempts = countRows("challenge_attempts");

      // Act
      MockHttpServletResponse response = call(route);

      // Assert
      assertThat(response.getStatus()).as(route.name()).isEqualTo(200);
      assertThat(response.getContentAsString()).contains(fill(route.marker(), route));
      if (route.body() != null) {
        assertThat(countRows("challenge_attempts")).as("own attempt").isEqualTo(attempts + 1);
      }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.player.PlayerRouteMembershipApiTest#routesAndUrlForms")
    @DisplayName("given an observer grant, when a player route is called, then it is served")
    void given_observerGrant_should_beServed(PlayerRoute route) throws Exception {
      // Arrange
      grantToCaller(GRANT_TYPE.OBSERVER, route);

      // Act
      MockHttpServletResponse response = call(route);

      // Assert
      assertThat(response.getStatus()).as(route.name()).isEqualTo(200);
      assertThat(response.getContentAsString()).contains(fill(route.marker(), route));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.player.PlayerRouteMembershipApiTest#routesAndUrlForms")
    @DisplayName("given a launcher grant, when a player route is called, then it is served")
    void given_launcherGrant_should_beServed(PlayerRoute route) throws Exception {
      // Arrange
      grantToCaller(GRANT_TYPE.LAUNCHER, route);

      // Act
      MockHttpServletResponse response = call(route);

      // Assert
      assertThat(response.getStatus()).as(route.name()).isEqualTo(200);
      assertThat(response.getContentAsString()).contains(fill(route.marker(), route));
    }
  }

  /** The rule is the observer routes' read decision: every kind of caller below is served. */
  abstract class MayRead {

    /** The caller is a member of a second tenant, so the non-prefixed scope holds both. */
    @BeforeEach
    void joinASecondTenant() throws Exception {
      tenantHelper.createTenantWithCurrentUser("player-route-second");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.player.PlayerRouteMembershipApiTest#routesAndUrlForms")
    @DisplayName("given a caller who may read, when a player route is called, then it is served")
    void given_callerWhoMayRead_should_beServed(PlayerRoute route) throws Exception {
      // Act
      MockHttpServletResponse response = call(route);

      // Assert
      assertThat(response.getStatus()).as(route.name()).isEqualTo(200);
      assertThat(response.getContentAsString()).contains(fill(route.marker(), route));
    }
  }

  @Nested
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("an administrator")
  class Administrator extends MayRead {}

  @Nested
  @WithMockUser(
      withCapabilities = {Capability.BYPASS},
      autoJoinDefaultTenant = true)
  @DisplayName("a tenant administrator by role")
  class TenantBypassAdministrator extends MayRead {}

  @Nested
  @WithMockUser(
      withCapabilities = {Capability.ACCESS_ASSESSMENT},
      autoJoinDefaultTenant = true)
  @DisplayName("a member holding the read capability on simulations and scenarios, with no grant")
  class ReadCapabilityHolder extends MayRead {}

  // -- HELPERS --

  private MockHttpServletResponse call(PlayerRoute route) throws Exception {
    return call(route, "");
  }

  private MockHttpServletResponse call(PlayerRoute route, String query) throws Exception {
    String uri = "/api" + fill(route.path(), route) + query;
    MockHttpServletRequestBuilder request =
        route.body() == null
            ? get(uri)
            : post(uri).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(route.body());
    return mvc.perform(request).andReturn().getResponse();
  }

  private String fill(String template, PlayerRoute route) {
    return template
        .replace("{target}", route.ofScenario() ? scenario : simulation)
        .replace("{channel}", channel)
        .replace("{challenge}", challenge)
        .replace("{document}", document);
  }

  private void grantToCaller(GRANT_TYPE type, PlayerRoute route) {
    grantToCaller(type, route.ofScenario(), route.ofScenario() ? scenario : simulation);
  }

  private void grantToCaller(GRANT_TYPE type, boolean ofScenario, String resourceId) {
    addGrantToCurrentUser(
        ofScenario ? GRANT_RESOURCE_TYPE.SCENARIO : GRANT_RESOURCE_TYPE.SIMULATION,
        type,
        resourceId);
  }

  private long countRows(String table) {
    return ((Number)
            entityManager.createNativeQuery("SELECT count(*) FROM " + table).getSingleResult())
        .longValue();
  }

  private void seedCallerAsPlayer() {
    seedPlayer("exercises", "exercise_id", simulation, caller);
    seedPlayer("scenarios", "scenario_id", scenario, caller);
  }

  private String expectationRow(String id) {
    return (String)
        entityManager
            .createNativeQuery(
                "SELECT row_to_json(e)::text FROM injects_expectations e"
                    + " WHERE inject_expectation_id = :id")
            .setParameter("id", id)
            .getSingleResult();
  }

  /** A document published to the simulation and to the scenario by an article of the channel. */
  private String seedDocumentOfBothParents() {
    String id = UUID.randomUUID().toString();
    update(
        "INSERT INTO documents (document_id, document_name, document_type, document_target,"
            + " tenant_id) VALUES (:id, :name, 'text/plain', :target, :tenant)",
        "id",
        id,
        "name",
        "player-route-" + id,
        "target",
        id + ".txt",
        "tenant",
        Tenant.DEFAULT_TENANT_UUID);
    for (String[] parent :
        new String[][] {{"article_exercise", simulation}, {"article_scenario", scenario}}) {
      String article = UUID.randomUUID().toString();
      update(
          "INSERT INTO articles (article_id, article_channel, "
              + parent[0]
              + ", article_name) VALUES (:id, :channel, :parent, :name)",
          "id",
          article,
          "channel",
          channel,
          "parent",
          parent[1],
          "name",
          "player-route-" + article);
      update(
          "INSERT INTO articles_documents (article_id, document_id) VALUES (:a, :d)",
          "a",
          article,
          "d",
          id);
    }
    return id;
  }

  /** A player of the simulation and of the scenario, who holds a challenge expectation. */
  private String seedOtherUserWithAnExpectation() {
    String user = UUID.randomUUID().toString();
    update(
        "INSERT INTO users (user_id, user_email, user_admin, user_status)"
            + " VALUES (:id, :email, false, 0)",
        "id",
        user,
        "email",
        "player-route-" + user + "@example.com");
    seedPlayer("exercises", "exercise_id", simulation, user);
    seedPlayer("scenarios", "scenario_id", scenario, user);
    otherUserExpectation = seedChallengeExpectation(user);
    return user;
  }

  private String seedChallengeExpectation(String userId) {
    String inject = UUID.randomUUID().toString();
    update(
        "INSERT INTO injects (inject_id, inject_title, inject_all_teams, inject_enabled,"
            + " inject_depends_duration, inject_exercise, tenant_id)"
            + " VALUES (:id, :title, false, true, 0, :simulation, :tenant)",
        "id",
        inject,
        "title",
        "player-route-" + inject,
        "simulation",
        simulation,
        "tenant",
        Tenant.DEFAULT_TENANT_UUID);
    update(
        "INSERT INTO injects_statuses (status_id, status_inject, status_name)"
            + " VALUES (:id, :inject, 'EXECUTED')",
        "id",
        UUID.randomUUID().toString(),
        "inject",
        inject);
    String expectation = UUID.randomUUID().toString();
    update(
        "INSERT INTO injects_expectations (inject_expectation_id, inject_id, exercise_id, user_id,"
            + " challenge_id, inject_expectation_type, inject_expiration_time)"
            + " VALUES (:id, :inject, :simulation, :user, :challenge, 'CHALLENGE', 3600)",
        "id",
        expectation,
        "inject",
        inject,
        "simulation",
        simulation,
        "user",
        userId,
        "challenge",
        challenge);
    return expectation;
  }

  private void seedPlayer(String prefix, String idColumn, String resourceId, String user) {
    String teams =
        "INSERT INTO "
            + prefix
            + "_teams ("
            + idColumn
            + ", team_id) VALUES (:a, :b) ON CONFLICT DO NOTHING";
    String users =
        "INSERT INTO "
            + prefix
            + "_teams_users ("
            + idColumn
            + ", team_id, user_id)"
            + " VALUES (:a, :b, :c)";
    update(teams, "a", resourceId, "b", team);
    update(users, "a", resourceId, "b", team, "c", user);
  }

  private String insert(String table, String idColumn, String nameColumn) {
    String id = UUID.randomUUID().toString();
    update(
        "INSERT INTO "
            + table
            + " ("
            + idColumn
            + ", "
            + nameColumn
            + ", tenant_id)"
            + " VALUES (:id, :name, :tenant)",
        "id",
        id,
        "name",
        "player-route-" + id,
        "tenant",
        Tenant.DEFAULT_TENANT_UUID);
    return id;
  }

  private void update(String sql, String... namesAndValues) {
    var query = entityManager.createNativeQuery(sql);
    for (int i = 0; i < namesAndValues.length; i += 2) {
      query.setParameter(namesAndValues[i], namesAndValues[i + 1]);
    }
    query.executeUpdate();
    entityManager.flush();
    entityManager.clear();
  }

  /**
   * Makes the document the logo of the channel of its articles too. A player page carries the logos
   * of those channels, whether an article is published or not, so it carries the document.
   */
  private void useTheDocumentAsTheChannelLogo(String tenantId, String channelId, String docId) {
    rowTenantScope.write(
        tenantId,
        () -> {
          Channel logoChannel = channelRepository.findById(channelId).orElseThrow();
          logoChannel.setLogoDark(documentRepository.findById(docId).orElseThrow());
          channelRepository.save(logoChannel);
          entityManager.flush();
        });
  }
}
