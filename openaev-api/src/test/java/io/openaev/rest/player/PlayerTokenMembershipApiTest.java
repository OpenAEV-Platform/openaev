package io.openaev.rest.player;

import static io.openaev.api.url_access_token.UrlAccessTokenApi.URL_ACCESS_COOKIE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Channel;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.ChannelRepository;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.service.FileService;
import io.openaev.utilstest.RowTenantScope;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Rule enforced by the player routes for a caller identified by a url access token alone: the
 * token's user must be a player of the simulation (or the scenario), and the token is bound to the
 * simulation of the route that names one. Not transactional: the rows are committed through an
 * auto-committing {@link JdbcTemplate} and removed on teardown.
 */
@DisplayName("Player routes serve a token holder who is a player of the simulation only")
class PlayerTokenMembershipApiTest extends IntegrationTest {

  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final String FILE_CONTENT = "player-token-file";
  private static final String ANSWER =
      "{\"lessons_answer_positive\":\"kept\",\"lessons_answer_negative\":\"changed\","
          + "\"lessons_answer_score\":5}";

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private FileService fileService;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private ChannelRepository channelRepository;
  @Autowired private DocumentRepository documentRepository;

  private JdbcTemplate jdbc;
  private final List<String[]> seededRows = new ArrayList<>();

  private String simulation;
  private String otherSimulation;
  private String scenario;
  private String channel;
  private String document;
  private String documentTarget;
  private String challenge;
  private String category;
  private String question;
  private String team;
  private String player;
  private String otherPlayer;
  private String otherPlayerExpectation;
  private String playerToken;
  private String notAPlayerToken;
  private String tokenOfOtherSimulation;

  /** One player route: path below the prefix, body of a POST, the text its answer must carry. */
  record PlayerRoute(String name, String path, String body, String shown) {
    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<PlayerRoute> routes() {
    return Stream.of(
        new PlayerRoute("player page", "/player/exercises/{sim}", null, "{sim}"),
        new PlayerRoute("channel", "/player/channels/{sim}/{channel}", null, "{channel}"),
        new PlayerRoute("challenges", "/player/simulations/{sim}/challenges", null, "{challenge}"),
        new PlayerRoute(
            "challenge validation",
            "/player/challenges/{sim}/{challenge}/validate",
            "{\"challenge_value\":\"wrong\"}",
            "{challenge}"),
        new PlayerRoute(
            "simulation documents", "/player/simulations/{sim}/documents", null, "{document}"),
        new PlayerRoute("documents", "/player/{sim}/documents", null, "{document}"),
        new PlayerRoute(
            "scenario documents", "/player/scenarios/{scenario}/documents", null, "{document}"),
        new PlayerRoute(
            "document file", "/player/{sim}/documents/{document}/file", null, FILE_CONTENT),
        new PlayerRoute(
            "lessons categories",
            "/player/lessons/exercise/{sim}/lessons_categories",
            null,
            "{category}"),
        new PlayerRoute(
            "lessons answer",
            "/player/lessons/exercise/{sim}/lessons_categories/{category}/lessons_questions/{question}/lessons_answers",
            ANSWER,
            "{question}"));
  }

  /** The routes that name the simulation of the token and answer with its documents. */
  static Stream<PlayerRoute> documentRoutes() {
    return routes().filter(r -> r.path().contains("documents") && !r.path().contains("scenario"));
  }

  /**
   * Each route on the tenant path, the only form an anonymous player reaches: the non-prefixed form
   * names no tenant and is refused for every token, as {@code PlayerDocumentsAnonymousRouteTest}
   * pins.
   */
  static Stream<Call> routesOnTheTenantPath(Stream<PlayerRoute> routes) {
    return routes.map(r -> new Call(r, "/api/tenants/" + TENANT));
  }

  record Call(PlayerRoute route, String prefix) {
    @Override
    public String toString() {
      return route.name();
    }
  }

  static Stream<Call> allRoutes() {
    return routesOnTheTenantPath(routes());
  }

  static Stream<Call> otherSimulationRoutes() {
    return routesOnTheTenantPath(documentRoutes());
  }

  @BeforeEach
  void seedASimulationWithAPlayerAndTokens() throws Exception {
    jdbc = new JdbcTemplate(dataSource);
    simulation = seedRow("exercises", "exercise_id", "exercise_name");
    otherSimulation = seedRow("exercises", "exercise_id", "exercise_name");
    scenario = seedRow("scenarios", "scenario_id", "scenario_name");
    channel = seedChannel();
    document = seedDocumentWithObject();
    team = seedRow("teams", "team_id", "team_name");
    player = seedUser();
    otherPlayer = seedUser();
    String notAPlayer = seedUser();
    for (String user : List.of(player, otherPlayer)) {
      seedMembership(user);
    }
    seedMembership(player, otherSimulation);
    seedArticleCarryingTheDocument("article_exercise", simulation);
    seedArticleCarryingTheDocument("article_exercise", otherSimulation);
    seedArticleCarryingTheDocument("article_scenario", scenario);
    useTheDocumentAsTheChannelLogo(TENANT, channel, document);
    challenge = seedRow("challenges", "challenge_id", "challenge_name");
    seedChallengeExpectation(player);
    otherPlayerExpectation = seedChallengeExpectation(otherPlayer);
    seedLessons();
    playerToken = seedUrlAccessToken(player, simulation);
    notAPlayerToken = seedUrlAccessToken(notAPlayer, simulation);
    tokenOfOtherSimulation = seedUrlAccessToken(player, otherSimulation);
  }

  @AfterEach
  void cleanup() throws Exception {
    for (int i = seededRows.size() - 1; i >= 0; i--) {
      String[] row = seededRows.get(i);
      jdbc.update("DELETE FROM " + row[0] + " WHERE " + row[1] + " = ?", row[2]);
    }
    seededRows.clear();
    fileService.deleteFile(TENANT, documentTarget);
  }

  @Nested
  @DisplayName("a token whose user is a player of the simulation")
  class Player {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.player.PlayerTokenMembershipApiTest#allRoutes")
    @DisplayName("given a player, when a player route is called, then it is served")
    void given_player_should_beServed(Call call) throws Exception {
      // Act
      MockHttpServletResponse response = send(call, playerToken, "");

      // Assert
      assertThat(response.getStatus()).as(call.toString()).isEqualTo(200);
      assertThat(response.getContentAsString()).contains(fill(call.route().shown()));
    }

    @Test
    @DisplayName("given a player, when a wrong value is tried, then its own attempt is recorded")
    void given_player_should_recordItsOwnAttempt() throws Exception {
      // Arrange
      long attempts = countRows("challenge_attempts");
      Call validation =
          allRoutes()
              .filter(c -> c.route().name().equals("challenge validation"))
              .findFirst()
              .get();

      // Act
      MockHttpServletResponse response = send(validation, playerToken, "");

      // Assert
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(countRows("challenge_attempts")).isEqualTo(attempts + 1);
    }
  }

  @Nested
  @DisplayName("a token whose user is not a player of the simulation")
  class NotAPlayer {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.player.PlayerTokenMembershipApiTest#allRoutes")
    @DisplayName(
        "given a user who is not a player, when a player route is called, then it is refused")
    void given_userWhoIsNotAPlayer_should_beRefused(Call call) throws Exception {
      // Arrange
      long attempts = countRows("challenge_attempts");
      long answers = countRows("lessons_answers");
      String expectation = expectationRow(otherPlayerExpectation);

      // Act
      MockHttpServletResponse response = send(call, notAPlayerToken, "");
      MockHttpServletResponse naming = send(call, notAPlayerToken, "?userId=" + otherPlayer);

      // Assert
      assertThat(response.getStatus()).as(call.toString()).isEqualTo(401);
      assertThat(response.getContentAsString()).doesNotContain(fill(call.route().shown()));
      assertThat(naming.getStatus()).as(call + " naming a player").isEqualTo(401);
      assertThat(naming.getContentAsString()).doesNotContain(fill(call.route().shown()));
      assertThat(countRows("challenge_attempts")).as(call + " attempts").isEqualTo(attempts);
      assertThat(countRows("lessons_answers")).as(call + " answers").isEqualTo(answers);
      assertThat(expectationRow(otherPlayerExpectation)).isEqualTo(expectation);
    }
  }

  @Nested
  @DisplayName("a token issued for another simulation")
  class OtherSimulation {

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.openaev.rest.player.PlayerTokenMembershipApiTest#otherSimulationRoutes")
    @DisplayName("given a token of another simulation, when documents are read, then it is refused")
    void given_tokenOfAnotherSimulation_should_beRefused(Call call) throws Exception {
      // Act
      MockHttpServletResponse response = send(call, tokenOfOtherSimulation, "");

      // Assert
      assertThat(response.getStatus()).as(call.toString()).isEqualTo(401);
      assertThat(response.getContentAsString()).doesNotContain(document);
    }
  }

  // -- HELPERS --

  private MockHttpServletResponse send(Call call, String token, String query) throws Exception {
    PlayerRoute route = call.route();
    String uri = call.prefix() + fill(route.path()) + query;
    MockHttpServletRequestBuilder request =
        route.body() == null
            ? get(uri)
            : post(uri).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(route.body());
    return mvc.perform(request.cookie(new Cookie(URL_ACCESS_COOKIE_NAME, token)))
        .andReturn()
        .getResponse();
  }

  private String fill(String template) {
    return template
        .replace("{sim}", simulation)
        .replace("{scenario}", scenario)
        .replace("{channel}", channel)
        .replace("{document}", document)
        .replace("{challenge}", challenge)
        .replace("{category}", category)
        .replace("{question}", question);
  }

  private long countRows(String table) {
    return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
  }

  private String expectationRow(String id) {
    return jdbc.queryForObject(
        "SELECT row_to_json(e)::text FROM injects_expectations e WHERE inject_expectation_id = ?",
        String.class,
        id);
  }

  // -- SEEDING (committed, cross-thread visible) --

  private String seedRow(String table, String idColumn, String nameColumn) {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO "
            + table
            + " ("
            + idColumn
            + ", "
            + nameColumn
            + ", tenant_id) VALUES (?, ?, ?)",
        id,
        "player-token-" + id,
        TENANT);
    seededRows.add(new String[] {table, idColumn, id});
    return id;
  }

  private String seedChannel() {
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO channels (channel_id, channel_type, channel_name, tenant_id)"
            + " VALUES (?, 'newsletter', ?, ?)",
        id,
        "player-token-" + id,
        TENANT);
    seededRows.add(new String[] {"channels", "channel_id", id});
    return id;
  }

  private String seedDocumentWithObject() throws Exception {
    byte[] content = FILE_CONTENT.getBytes(StandardCharsets.UTF_8);
    documentTarget = UUID.randomUUID() + ".txt";
    fileService.uploadFile(
        TENANT,
        documentTarget,
        new ByteArrayInputStream(content),
        content.length,
        MediaType.TEXT_PLAIN_VALUE);
    String id = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO documents (document_id, document_name, document_type, document_target,"
            + " tenant_id) VALUES (?, ?, 'text/plain', ?, ?)",
        id,
        "player-token-" + id,
        documentTarget,
        TENANT);
    seededRows.add(new String[] {"documents", "document_id", id});
    return id;
  }

  /** An article of the channel carrying the document, which publishes it to the players. */
  private void seedArticleCarryingTheDocument(String parentColumn, String parentId) {
    String article = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO articles (article_id, article_channel, "
            + parentColumn
            + ", article_name) VALUES (?, ?, ?, ?)",
        article,
        channel,
        parentId,
        "player-token-" + article);
    seededRows.add(new String[] {"articles", "article_id", article});
    jdbc.update(
        "INSERT INTO articles_documents (article_id, document_id) VALUES (?, ?)",
        article,
        document);
    seededRows.add(new String[] {"articles_documents", "article_id", article});
  }

  private String seedUser() {
    String user = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO users (user_id, user_email, user_admin, user_status) VALUES (?, ?, false, 0)",
        user,
        "player-token-" + user + "@example.com");
    seededRows.add(new String[] {"users", "user_id", user});
    return user;
  }

  /** The user is a player of the simulation and of the scenario, through the shared team. */
  private void seedMembership(String user) {
    seedMembership(user, simulation);
    jdbc.update(
        "INSERT INTO scenarios_teams (scenario_id, team_id) VALUES (?, ?)"
            + " ON CONFLICT DO NOTHING",
        scenario,
        team);
    seededRows.add(new String[] {"scenarios_teams", "scenario_id", scenario});
    jdbc.update(
        "INSERT INTO scenarios_teams_users (scenario_id, team_id, user_id) VALUES (?, ?, ?)",
        scenario,
        team,
        user);
    seededRows.add(new String[] {"scenarios_teams_users", "scenario_id", scenario});
    jdbc.update("INSERT INTO users_teams (user_id, team_id) VALUES (?, ?)", user, team);
    seededRows.add(new String[] {"users_teams", "user_id", user});
  }

  private void seedMembership(String user, String simulationId) {
    jdbc.update(
        "INSERT INTO exercises_teams (exercise_id, team_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        simulationId,
        team);
    seededRows.add(new String[] {"exercises_teams", "exercise_id", simulationId});
    jdbc.update(
        "INSERT INTO exercises_teams_users (exercise_id, team_id, user_id) VALUES (?, ?, ?)",
        simulationId,
        team,
        user);
    seededRows.add(new String[] {"exercises_teams_users", "exercise_id", simulationId});
  }

  private String seedChallengeExpectation(String userId) {
    String inject = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects (inject_id, inject_title, inject_all_teams, inject_enabled,"
            + " inject_depends_duration, inject_exercise, tenant_id)"
            + " VALUES (?, ?, false, true, 0, ?, ?)",
        inject,
        "player-token-" + inject,
        simulation,
        TENANT);
    seededRows.add(new String[] {"injects", "inject_id", inject});
    jdbc.update(
        "INSERT INTO injects_statuses (status_id, status_inject, status_name) VALUES (?, ?,"
            + " 'EXECUTED')",
        UUID.randomUUID().toString(),
        inject);
    String expectation = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects_expectations (inject_expectation_id, inject_id, exercise_id, user_id,"
            + " challenge_id, inject_expectation_type, inject_expiration_time) VALUES (?, ?, ?, ?,"
            + " ?, 'CHALLENGE', 3600)",
        expectation,
        inject,
        simulation,
        userId,
        challenge);
    seededRows.add(new String[] {"injects_expectations", "inject_expectation_id", expectation});
    return expectation;
  }

  private void seedLessons() {
    category = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO lessons_categories (lessons_category_id, lessons_category_name,"
            + " lessons_category_order, lessons_category_exercise) VALUES (?, ?, 0, ?)",
        category,
        "player-token-" + category,
        simulation);
    seededRows.add(new String[] {"lessons_categories", "lessons_category_id", category});
    jdbc.update(
        "INSERT INTO lessons_categories_teams (lessons_category_id, team_id) VALUES (?, ?)",
        category,
        team);
    seededRows.add(new String[] {"lessons_categories_teams", "lessons_category_id", category});
    question = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO lessons_questions (lessons_question_id, lessons_question_content,"
            + " lessons_question_order, lessons_question_category) VALUES (?, ?, 0, ?)",
        question,
        "player-token-" + question,
        category);
    seededRows.add(new String[] {"lessons_questions", "lessons_question_id", question});
    seededRows.add(new String[] {"lessons_answers", "lessons_answer_question", question});
  }

  private String seedUrlAccessToken(String userId, String simulationId) {
    String raw = "player-token-" + UUID.randomUUID();
    jdbc.update(
        "INSERT INTO url_access_token (id, token_hash, url, user_id, exercise_id, expires_at)"
            + " VALUES (?, ?, ?, ?, ?, now() + interval '30 days')",
        UUID.randomUUID().toString(),
        sha256Hex(raw),
        "/" + TENANT + "/challenges/" + simulationId,
        userId,
        simulationId);
    seededRows.add(new String[] {"url_access_token", "token_hash", sha256Hex(raw)});
    return raw;
  }

  private static String sha256Hex(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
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
