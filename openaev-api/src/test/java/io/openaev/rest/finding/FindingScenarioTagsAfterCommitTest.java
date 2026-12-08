package io.openaev.rest.finding;

import static io.openaev.rest.finding.FindingApi.TENANT_FINDING_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Tenant;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.FindingFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.FindingComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.fixtures.composers.TagComposer;
import io.openaev.utils.mockUser.WithMockUser;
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

/**
 * Not {@code @Transactional}: rows are committed first, so a lazy tag set left open reads as empty.
 */
@WithMockUser(isAdmin = true)
@DisplayName("Scenario tags in a finding response, once the transaction is over")
class FindingScenarioTagsAfterCommitTest extends IntegrationTest {

  private static final String DEFAULT_TENANT = Tenant.DEFAULT_TENANT_UUID;

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private FindingComposer findingComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private TagComposer tagComposer;

  private FindingComposer.Composer findingWrapper;
  private ScenarioComposer.Composer scenarioWrapper;
  private InjectComposer.Composer injectWrapper;
  private List<String> tagIds;

  @BeforeEach
  void seedAFindingOfAScenarioCarryingTwoTags() {
    tenantHelper.attachCurrentUserToTenant(DEFAULT_TENANT);
    findingComposer.reset();
    injectComposer.reset();
    exerciseComposer.reset();
    scenarioComposer.reset();
    tagComposer.reset();

    TagComposer.Composer firstTag =
        tagComposer.forTag(TagFixture.getTagWithText("first-" + UUID.randomUUID()));
    TagComposer.Composer secondTag =
        tagComposer.forTag(TagFixture.getTagWithText("second-" + UUID.randomUUID()));
    injectWrapper = injectComposer.forInject(InjectFixture.getDefaultInject());
    findingWrapper =
        findingComposer
            .forFinding(FindingFixture.createDefaultTextFindingWithRandomValue())
            .withInject(injectWrapper);
    scenarioWrapper =
        scenarioComposer
            .forScenario(ScenarioFixture.getScenario())
            .withTag(firstTag)
            .withTag(secondTag)
            .withSimulation(
                exerciseComposer
                    .forExercise(ExerciseFixture.createDefaultExercise())
                    .withInject(injectWrapper));
    inDefaultTenant(
        () -> {
          scenarioWrapper.persist();
          findingWrapper.persist();
        });
    tagIds = List.of(firstTag.get().getId(), secondTag.get().getId());
  }

  @AfterEach
  void removeTheSeed() {
    inDefaultTenant(
        () -> {
          findingWrapper.delete();
          scenarioWrapper.delete();
        });
  }

  @Nested
  @DisplayName("Reading findings")
  class ReadingFindings {

    @Test
    @DisplayName("given a finding of a scenario with tags, should list the tags of its scenario")
    void given_findingOfScenarioWithTags_should_listTheTagsOfItsScenario() throws Exception {
      // -- Act & Assert --
      mvc.perform(get(TENANT_FINDING_URI + "/{id}", DEFAULT_TENANT, findingWrapper.get().getId()))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath("$.finding_scenario.scenario_tags", containsInAnyOrder(tagIds.toArray())));
    }

    @Test
    @DisplayName("given findings of a scenario with tags, should list the tags in the search")
    void given_findingsOfScenarioWithTags_should_listTheTagsInTheSearch() throws Exception {
      // -- Act & Assert --
      mvc.perform(
              post(TENANT_FINDING_URI + "/search", DEFAULT_TENANT)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      asJsonString(
                          PaginationFixture.simpleTextSearch(
                              findingWrapper.get().getValueDisplay())))
                  .with(csrf()))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath(
                  "$.content[0].finding_scenario.scenario_tags",
                  containsInAnyOrder(tagIds.toArray())));
    }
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
