package io.openaev.rest.lessons;

import static io.openaev.rest.lessons.ExerciseLessonsApi.EXERCISE_URL;
import static io.openaev.utils.fixtures.TeamFixture.createTeamWithName;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.LessonsCategoryFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.LessonsCategoryComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.mockUser.TestUserHolder;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Not {@code @Transactional}: rows are committed first, so a lazy team list left open reads as
 * empty.
 */
@WithMockUser(isAdmin = true)
@DisplayName("Teams of a lessons category in the response, once the transaction is over")
class LessonsCategoryTeamsAfterCommitTest extends IntegrationTest {

  private static final String DEFAULT_TENANT = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TestUserHolder testUserHolder;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private LessonsCategoryComposer lessonsCategoryComposer;
  @Autowired private TeamComposer teamComposer;

  private ExerciseComposer.Composer exerciseWrapper;
  private TeamComposer.Composer teamWrapper;
  private String exerciseId;
  private String categoryId;
  private String teamId;
  private String userId;

  @BeforeEach
  void seedACategoryOfATeamHoldingAUser() {
    tenantHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
    exerciseComposer.reset();
    lessonsCategoryComposer.reset();
    teamComposer.reset();

    User user = testUserHolder.get();
    var team = createTeamWithName("lessons-team-" + UUID.randomUUID());
    team.setTenant(new Tenant(DEFAULT_TENANT));
    team.setUsers(new ArrayList<>(List.of(user)));
    teamWrapper = teamComposer.forTeam(team);
    var category = LessonsCategoryFixture.createDefaultLessonsCategory();
    category.setTeams(new ArrayList<>(List.of(team)));
    var categoryWrapper = lessonsCategoryComposer.forLessonsCategory(category);
    exerciseWrapper =
        exerciseComposer
            .forExercise(ExerciseFixture.createDefaultExercise())
            .withLessonCategory(categoryWrapper);
    inDefaultTenant(
        () -> {
          teamWrapper.persist();
          exerciseWrapper.persist();
        });
    exerciseId = exerciseWrapper.get().getId();
    categoryId = category.getId();
    teamId = team.getId();
    userId = user.getId();
  }

  @AfterEach
  void removeTheSeed() {
    inDefaultTenant(
        () -> {
          exerciseWrapper.delete();
          teamWrapper.delete();
        });
  }

  @Nested
  @DisplayName("Answers carrying a category")
  class AnswersCarryingACategory {

    @Test
    @DisplayName("given a category with a team, should list its teams and users when listed")
    void given_categoryWithTeam_should_listTeamsAndUsers_when_listed() throws Exception {
      // -- Act & Assert --
      assertCarriesTeamAndUser(
          mvc.perform(get(EXERCISE_URL + "{id}/lessons_categories", exerciseId)), "$[0]");
    }

    @Test
    @DisplayName("given a category with a team, should list its teams and users when updated")
    void given_categoryWithTeam_should_listTeamsAndUsers_when_updated() throws Exception {
      // -- Act & Assert --
      assertCarriesTeamAndUser(
          mvc.perform(
              put(EXERCISE_URL + "{id}/lessons_categories/{categoryId}", exerciseId, categoryId)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      "{\"lessons_category_name\":\"renamed\",\"lessons_category_description\":\"d\","
                          + "\"lessons_category_order\":1}")
                  .with(csrf())),
          "$");
    }

    @Test
    @DisplayName("given a category with a team, should list its teams and users when teams are set")
    void given_categoryWithTeam_should_listTeamsAndUsers_when_teamsAreSet() throws Exception {
      // -- Act & Assert --
      assertCarriesTeamAndUser(
          mvc.perform(
              put(
                      EXERCISE_URL + "{id}/lessons_categories/{categoryId}/teams",
                      exerciseId,
                      categoryId)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"lessons_category_teams\":[\"" + teamId + "\"]}")
                  .with(csrf())),
          "$");
    }

    @Test
    @DisplayName("given a category with a team, should list its teams and users when reset")
    void given_categoryWithTeam_should_listTeamsAndUsers_when_reset() throws Exception {
      // -- Act & Assert --
      assertCarriesTeamAndUser(
          mvc.perform(post(EXERCISE_URL + "{id}/lessons_answers_reset", exerciseId).with(csrf())),
          "$[0]");
    }
  }

  private void assertCarriesTeamAndUser(ResultActions call, String category) throws Exception {
    call.andExpect(status().isOk())
        .andExpect(jsonPath(category + ".lessons_category_teams", hasSize(1)))
        .andExpect(jsonPath(category + ".lessons_category_teams", contains(teamId)))
        .andExpect(jsonPath(category + ".lessons_category_users", contains(userId)));
  }

  private void inDefaultTenant(Runnable work) {
    tenantTx.execute(
        TxCtx.forTenant(DEFAULT_TENANT),
        () -> {
          work.run();
          return null;
        });
  }
}
