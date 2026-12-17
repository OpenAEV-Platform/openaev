package io.openaev.service;

import static io.openaev.api.lessons.LessonsMapper.copyInput;
import static java.time.Instant.now;

import io.openaev.context.TxCtx;
import io.openaev.database.model.LessonsAnswer;
import io.openaev.database.model.LessonsCategory;
import io.openaev.database.model.LessonsQuestion;
import io.openaev.database.model.Team;
import io.openaev.database.repository.LessonsAnswerRepository;
import io.openaev.database.repository.LessonsCategoryRepository;
import io.openaev.database.repository.LessonsQuestionRepository;
import io.openaev.database.specification.LessonsAnswerSpecification;
import io.openaev.database.specification.LessonsCategorySpecification;
import io.openaev.database.specification.LessonsQuestionSpecification;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.lessons.form.LessonsCategoryUpdateInput;
import io.openaev.service.scenario.ScenarioService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
public class LessonsService {
  private final LessonsQuestionRepository lessonsQuestionRepository;
  private final LessonsAnswerRepository lessonsAnswerRepository;
  private final LessonsCategoryRepository lessonsCategoryRepository;
  private final TeamService teamService;

  // Lazy: the scenario service is built from the workflow service, which uses this one.
  private final ObjectProvider<ScenarioService> scenarioServiceProvider;

  // -- LIST --

  /**
   * @throws ElementNotFoundException when the scenario lies outside the request's scope
   */
  @Transactional(readOnly = true)
  public List<LessonsCategory> categoriesOfScenario(
      @NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    return scopedCategories(ctx, scenarioId);
  }

  /**
   * @throws ElementNotFoundException when the scenario lies outside the request's scope
   */
  @Transactional(readOnly = true)
  public List<LessonsQuestion> questionsOfScenario(
      @NotNull final TxCtx ctx, @NotBlank final String scenarioId) {
    return scopedCategories(ctx, scenarioId).stream()
        .flatMap(
            category ->
                this.lessonsQuestionRepository
                    .findAll(LessonsQuestionSpecification.fromCategory(category.getId()))
                    .stream())
        .toList();
  }

  /**
   * @throws ElementNotFoundException when the scenario lies outside the request's scope, or the
   *     category belongs to another scenario
   */
  @Transactional(readOnly = true)
  public List<LessonsQuestion> questionsOfScenarioCategory(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String lessonsCategoryId) {
    pairedCategory(ctx, scenarioId, lessonsCategoryId);
    return this.lessonsQuestionRepository.findAll(
        LessonsQuestionSpecification.fromCategory(lessonsCategoryId));
  }

  // -- CREATE --

  /**
   * @throws ElementNotFoundException when the scenario lies outside the request's scope, or the
   *     category belongs to another scenario
   */
  @Transactional(rollbackFor = Exception.class)
  public LessonsQuestion createQuestionOfScenarioCategory(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String lessonsCategoryId,
      @NotNull final LessonsQuestion lessonsQuestion) {
    lessonsQuestion.setCategory(pairedCategory(ctx, scenarioId, lessonsCategoryId));
    return this.lessonsQuestionRepository.save(lessonsQuestion);
  }

  // -- UPDATE --

  /**
   * @throws ElementNotFoundException when the scenario lies outside the request's scope, or the
   *     category belongs to another scenario
   */
  @Transactional(rollbackFor = Exception.class)
  public LessonsCategory updateCategoryOfScenario(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String lessonsCategoryId,
      @NotNull final LessonsCategoryUpdateInput input) {
    LessonsCategory lessonsCategory = pairedCategory(ctx, scenarioId, lessonsCategoryId);
    copyInput(input, lessonsCategory);
    lessonsCategory.setUpdated(now());
    return this.lessonsCategoryRepository.save(lessonsCategory);
  }

  /**
   * Only the teams of the scenario's tenant are linked.
   *
   * @throws ElementNotFoundException when the scenario lies outside the request's scope, or the
   *     category belongs to another scenario
   */
  @Transactional(rollbackFor = Exception.class)
  public LessonsCategory updateTeamsOfScenarioCategory(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String lessonsCategoryId,
      final List<String> teamIds) {
    LessonsCategory lessonsCategory = pairedCategory(ctx, scenarioId, lessonsCategoryId);
    lessonsCategory.setTeams(
        new ArrayList<>(
            this.teamService.teams(lessonsCategory.getScenario().getTenant().getId(), teamIds)));
    return this.lessonsCategoryRepository.save(lessonsCategory);
  }

  // -- DELETE --

  /**
   * @throws ElementNotFoundException when the scenario lies outside the request's scope, or the
   *     category belongs to another scenario
   */
  @Transactional(rollbackFor = Exception.class)
  public void deleteCategoryOfScenario(
      @NotNull final TxCtx ctx,
      @NotBlank final String scenarioId,
      @NotBlank final String lessonsCategoryId) {
    this.lessonsCategoryRepository.delete(pairedCategory(ctx, scenarioId, lessonsCategoryId));
  }

  /**
   * Reset the answers for all lessons of a given simulation
   *
   * @param simulationId the simulation ID
   */
  public void resetLessonsAnswer(String simulationId) {
    List<LessonsAnswer> lessonsAnswers =
        lessonsCategoryRepository
            .findAll(LessonsCategorySpecification.fromExercise(simulationId))
            .stream()
            .flatMap(
                lessonsCategory ->
                    lessonsQuestionRepository
                        .findAll(LessonsQuestionSpecification.fromCategory(lessonsCategory.getId()))
                        .stream()
                        .flatMap(
                            lessonsQuestion ->
                                lessonsAnswerRepository
                                    .findAll(
                                        LessonsAnswerSpecification.fromQuestion(
                                            lessonsQuestion.getId()))
                                    .stream()))
            .toList();
    if (!lessonsAnswers.isEmpty()) {
      lessonsAnswerRepository.deleteAllLessonsAnswersQuestionsCategoriesByExerciseId(simulationId);
    }
  }

  /**
   * Removes a list of teams from a simulation
   *
   * @param simulationId simulation ID
   * @param teamIds teams to remove
   */
  public void removeTeamsForSimulation(String simulationId, List<String> teamIds) {
    this.lessonsCategoryRepository.removeTeamsForExercise(simulationId, teamIds);
  }

  /**
   * Reconciles lesson targets against the current workflow scope so removed teams disappear from
   * the UI as soon as the scope changes.
   */
  @Transactional
  public void pruneTeamsForSimulation(String simulationId, List<String> scopedTeamIds) {
    pruneTeams(
        lessonsCategoryRepository.findAll(LessonsCategorySpecification.fromExercise(simulationId)),
        scopedTeamIds);
  }

  /**
   * Reconciles lesson targets against the current workflow scope so removed teams disappear from
   * the UI as soon as the scope changes.
   */
  @Transactional
  public void pruneTeamsForScenario(String scenarioId, List<String> scopedTeamIds) {
    pruneTeams(
        lessonsCategoryRepository.findAll(LessonsCategorySpecification.fromScenario(scenarioId)),
        scopedTeamIds);
  }

  private void pruneTeams(List<LessonsCategory> categories, List<String> scopedTeamIds) {
    Set<String> validTeamIds = new HashSet<>(scopedTeamIds == null ? List.of() : scopedTeamIds);
    for (LessonsCategory category : categories) {
      List<Team> currentTeams = category.getTeams() == null ? List.of() : category.getTeams();
      List<Team> remainingTeams =
          currentTeams.stream().filter(team -> validTeamIds.contains(team.getId())).toList();
      if (remainingTeams.size() != currentTeams.size()) {
        category.setTeams(new ArrayList<>(remainingTeams));
        lessonsCategoryRepository.save(category);
      }
    }
  }

  private List<LessonsCategory> scopedCategories(TxCtx ctx, String scenarioId) {
    this.scenarioServiceProvider.getObject().existsInScope(ctx, scenarioId);
    return this.lessonsCategoryRepository.findAll(
        LessonsCategorySpecification.fromScenario(scenarioId));
  }

  private LessonsCategory pairedCategory(TxCtx ctx, String scenarioId, String lessonsCategoryId) {
    this.scenarioServiceProvider.getObject().existsInScope(ctx, scenarioId);
    return this.lessonsCategoryRepository
        .findById(lessonsCategoryId)
        .filter(
            category ->
                category.getScenario() != null && scenarioId.equals(category.getScenario().getId()))
        .orElseThrow(ElementNotFoundException::new);
  }
}
