package io.openaev.rest.channel;

import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.integration.impl.injectors.channel.ChannelInjectorIntegrationFactory;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.utils.fixtures.ArticleFixture;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.ChannelFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.ScenarioFixture;
import io.openaev.utils.fixtures.composers.ArticleComposer;
import io.openaev.utils.fixtures.composers.ChannelComposer;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.fixtures.composers.ScenarioComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("The articles of a simulation carry the virtual publication of its channel injects")
class ChannelArticleVirtualPublicationApiTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private ChannelInjectorIntegrationFactory channelInjectorIntegrationFactory;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private ArticleComposer articleComposer;
  @Autowired private ChannelComposer channelComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private InjectService injectService;

  @BeforeEach
  void registerChannelContract() throws Exception {
    exerciseComposer.reset();
    articleComposer.reset();
    channelComposer.reset();
    injectComposer.reset();
    injectorContractComposer.reset();
    scenarioComposer.reset();
    builtinConnectorRegistration.register(
        channelInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
  }

  private ArticleComposer.Composer newArticle() {
    return articleComposer
        .forArticle(ArticleFixture.getArticleNoChannel())
        .withChannel(channelComposer.forChannel(ChannelFixture.getChannel()));
  }

  private InjectComposer.Composer newInject(InjectorContractComposer.Composer contract) {
    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withInjectorContract(contract);
  }

  private InjectComposer.Composer newPublishInject(ArticleComposer.Composer article) {
    return newInject(
        injectorContractComposer
            .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
            .withArticle(article));
  }

  private InjectComposer.Composer newOtherInject() {
    return newInject(
        injectorContractComposer.forInjectorContract(
            InjectorContractFixture.createDefaultInjectorContract()));
  }

  private static String scheduledOf(String articleId) {
    return "$[?(@.article_id == '" + articleId + "')].article_is_scheduled";
  }

  @Nested
  @DisplayName("Listing the articles of a simulation")
  class ArticlesOfSimulation {

    @Test
    @DisplayName("a simulation with a channel publish inject and another inject lists its articles")
    void given_publishInjectAndOtherInject_should_listArticleWithVirtualPublication()
        throws Exception {
      // Arrange
      ArticleComposer.Composer published = newArticle();
      ArticleComposer.Composer notPublished = newArticle();
      ExerciseComposer.Composer simulation =
          exerciseComposer
              .forExercise(ExerciseFixture.getExercise())
              .withArticle(published)
              .withArticle(notPublished)
              .withInject(newPublishInject(published))
              .withInject(newOtherInject());
      published.get().setExercise(simulation.get());
      notPublished.get().setExercise(simulation.get());
      Exercise exercise = simulation.persist().get();

      // Act
      MvcResult result =
          mvc.perform(get(tenantUri(TENANT_EXERCISE_URI + "/" + exercise.getId() + "/articles")))
              .andReturn();

      // Assert
      assertEquals(200, result.getResponse().getStatus());
      String body = result.getResponse().getContentAsString();
      assertThatJson(body).isArray().hasSize(2);
      assertThatJson(body)
          .node("[0]")
          .isObject()
          .containsOnlyKeys(
              "article_id",
              "article_name",
              "article_content",
              "article_author",
              "article_shares",
              "article_likes",
              "article_comments",
              "article_exercise",
              "article_scenario",
              "article_channel",
              "article_documents",
              "article_virtual_publication",
              "article_is_scheduled");
      assertThatJson(body)
          .inPath(scheduledOf(published.get().getId()))
          .isArray()
          .containsExactly(true);
      assertThatJson(body)
          .inPath(scheduledOf(notPublished.get().getId()))
          .isArray()
          .containsExactly(false);
    }
  }

  @Nested
  @DisplayName("Finding the channel publish injects of a parent")
  class ChannelPublishFinders {

    @Test
    @DisplayName(
        "the channel publish finders of a simulation and a scenario skip the other injects")
    void given_publishInjectAndOtherInject_should_findOnlyThePublishInject() {
      // Arrange
      ArticleComposer.Composer published = newArticle();
      InjectComposer.Composer simulationPublish = newPublishInject(published);
      exerciseComposer
          .forExercise(ExerciseFixture.getExercise())
          .withArticle(published)
          .withInject(simulationPublish)
          .withInject(newOtherInject())
          .persist();
      ArticleComposer.Composer scenarioPublished = newArticle();
      InjectComposer.Composer scenarioPublish = newPublishInject(scenarioPublished);
      scenarioComposer
          .forScenario(ScenarioFixture.getScenario())
          .withArticle(scenarioPublished)
          .withInject(scenarioPublish)
          .withInject(newOtherInject())
          .persist();

      // Act
      List<String> ofSimulation =
          injectService
              .findChannelPublishBySimulationId(simulationPublish.get().getExercise().getId())
              .stream()
              .map(Inject::getId)
              .toList();
      List<String> ofScenario =
          injectService
              .findChannelPublishByScenarioId(scenarioPublish.get().getScenario().getId())
              .stream()
              .map(Inject::getId)
              .toList();

      // Assert
      assertEquals(List.of(simulationPublish.get().getId()), ofSimulation);
      assertEquals(List.of(scenarioPublish.get().getId()), ofScenario);
    }
  }
}
