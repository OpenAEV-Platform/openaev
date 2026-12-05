package io.openaev.rest.lessons;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.rest.lessons.LessonsCategoryHydration.hydrateForResponse;
import static io.openaev.rest.scenario.ScenarioApi.SCENARIO_URI;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static java.time.Instant.now;

import io.openaev.aop.AccessControl;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.*;
import io.openaev.database.specification.LessonsCategorySpecification;
import io.openaev.database.specification.LessonsQuestionSpecification;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.lessons.form.*;
import io.openaev.service.scenario.ScenarioService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class ScenarioLessonsApi extends RestBehavior {

  private final ScenarioService scenarioService;
  private final TeamRepository teamRepository;
  private final LessonsTemplateRepository lessonsTemplateRepository;
  private final LessonsCategoryRepository lessonsCategoryRepository;
  private final LessonsQuestionRepository lessonsQuestionRepository;
  private final LessonsAnswerRepository lessonsAnswerRepository;
  private final UserRepository userRepository;

  @GetMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_categories",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_categories"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public Iterable<LessonsCategory> scenarioLessonsCategories(
      TxCtx ctx, @PathVariable String scenarioId) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    return hydrateForResponse(
        lessonsCategoryRepository.findAll(LessonsCategorySpecification.fromScenario(scenarioId)));
  }

  @PostMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_apply_template/{lessonsTemplateId}",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_apply_template/{lessonsTemplateId}"
  })
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  @Transactional(rollbackFor = Exception.class)
  // TxCtx scopes the template lookup so a cross-tenant template is not found. Not used directly.
  public Iterable<LessonsCategory> applyScenarioLessonsTemplate(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String scenarioId,
      @PathVariable String lessonsTemplateId) {
    Scenario scenario =
        scenarioService.findInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    LessonsTemplate lessonsTemplate =
        lessonsTemplateRepository
            .findById(lessonsTemplateId)
            .orElseThrow(ElementNotFoundException::new);
    List<LessonsTemplateCategory> lessonsTemplateCategories =
        lessonsTemplate.getCategories().stream().toList();
    for (LessonsTemplateCategory lessonsTemplateCategory : lessonsTemplateCategories) {
      LessonsCategory lessonsCategory = new LessonsCategory();
      lessonsCategory.setScenario(scenario);
      lessonsCategory.setName(lessonsTemplateCategory.getName());
      lessonsCategory.setDescription(lessonsTemplateCategory.getDescription());
      lessonsCategory.setOrder(lessonsTemplateCategory.getOrder());
      lessonsCategoryRepository.save(lessonsCategory);
      List<LessonsQuestion> lessonsQuestions =
          lessonsTemplateCategory.getQuestions().stream()
              .map(
                  lessonsTemplateQuestion -> {
                    LessonsQuestion lessonsQuestion = new LessonsQuestion();
                    lessonsQuestion.setCategory(lessonsCategory);
                    lessonsQuestion.setContent(lessonsTemplateQuestion.getContent());
                    lessonsQuestion.setExplanation(lessonsTemplateQuestion.getExplanation());
                    lessonsQuestion.setOrder(lessonsTemplateQuestion.getOrder());
                    return lessonsQuestion;
                  })
              .toList();
      lessonsQuestionRepository.saveAll(lessonsQuestions);
    }
    return hydrateForResponse(
        lessonsCategoryRepository.findAll(LessonsCategorySpecification.fromScenario(scenarioId)));
  }

  @PostMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_categories",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_categories"
  })
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  @Transactional(rollbackFor = Exception.class)
  public LessonsCategory createScenarioLessonsCategory(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String scenarioId,
      @Valid @RequestBody LessonsCategoryCreateInput input) {
    Scenario scenario =
        scenarioService.findInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    LessonsCategory lessonsCategory = new LessonsCategory();
    lessonsCategory.setUpdateAttributes(input);
    lessonsCategory.setScenario(scenario);
    return lessonsCategoryRepository.save(lessonsCategory);
  }

  @PostMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_empty",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_empty"
  })
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  @Transactional(rollbackFor = Exception.class)
  public Iterable<LessonsCategory> emptyScenarioLessons(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx, @PathVariable String scenarioId) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    List<LessonsCategory> lessonsCategories =
        lessonsCategoryRepository
            .findAll(LessonsCategorySpecification.fromScenario(scenarioId))
            .stream()
            .toList();
    lessonsCategoryRepository.deleteAll(lessonsCategories);
    lessonsCategories =
        lessonsCategoryRepository
            .findAll(LessonsCategorySpecification.fromScenario(scenarioId))
            .stream()
            .toList();
    return hydrateForResponse(lessonsCategories);
  }

  @PutMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}"
  })
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  @Transactional(rollbackFor = Exception.class)
  public LessonsCategory updateScenarioLessonsCategory(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String scenarioId,
      @PathVariable String lessonsCategoryId,
      @Valid @RequestBody LessonsCategoryUpdateInput input) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    LessonsCategory lessonsTemplateCategory = categoryOfScenario(scenarioId, lessonsCategoryId);
    lessonsTemplateCategory.setUpdateAttributes(input);
    lessonsTemplateCategory.setUpdated(now());
    return hydrateForResponse(lessonsCategoryRepository.save(lessonsTemplateCategory));
  }

  @DeleteMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}"
  })
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  @Transactional(rollbackFor = Exception.class)
  public void deleteScenarioLessonsCategory(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String scenarioId,
      @PathVariable String lessonsCategoryId) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    lessonsCategoryRepository.delete(categoryOfScenario(scenarioId, lessonsCategoryId));
  }

  @PutMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/teams",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/teams"
  })
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  @Transactional(rollbackFor = Exception.class)
  public LessonsCategory updateScenarioLessonsCategoryTeams(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String scenarioId,
      @PathVariable String lessonsCategoryId,
      @Valid @RequestBody LessonsCategoryTeamsInput input) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    LessonsCategory lessonsCategory = categoryOfScenario(scenarioId, lessonsCategoryId);
    Iterable<Team> lessonsCategoryTeams =
        teamRepository.findAllByIdInTenant(input.getTeamIds(), parentTenantId(lessonsCategory));
    lessonsCategory.setTeams(fromIterable(lessonsCategoryTeams));
    return hydrateForResponse(lessonsCategoryRepository.save(lessonsCategory));
  }

  /** The tenant of the scenario, or of the simulation, the lessons category belongs to. */
  private static String parentTenantId(LessonsCategory lessonsCategory) {
    return lessonsCategory.getScenario() != null
        ? lessonsCategory.getScenario().getTenant().getId()
        : lessonsCategory.getExercise().getTenant().getId();
  }

  @GetMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_questions",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_questions"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public Iterable<LessonsQuestion> scenarioLessonsQuestions(
      TxCtx ctx, @PathVariable String scenarioId) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    return lessonsCategoryRepository
        .findAll(LessonsCategorySpecification.fromScenario(scenarioId))
        .stream()
        .flatMap(
            lessonsCategory ->
                lessonsQuestionRepository
                    .findAll(LessonsQuestionSpecification.fromCategory(lessonsCategory.getId()))
                    .stream())
        .toList();
  }

  @GetMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/lessons_questions",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/lessons_questions"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SCENARIO)
  public Iterable<LessonsQuestion> scenarioLessonsCategoryQuestions(
      TxCtx ctx, @PathVariable String scenarioId, @PathVariable String lessonsCategoryId) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    categoryOfScenario(scenarioId, lessonsCategoryId);
    return lessonsQuestionRepository.findAll(
        LessonsQuestionSpecification.fromCategory(lessonsCategoryId));
  }

  @PostMapping({
    SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/lessons_questions",
    TENANT_SCENARIO_URI + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/lessons_questions"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  public LessonsQuestion createScenarioLessonsQuestion(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String scenarioId,
      @PathVariable String lessonsCategoryId,
      @Valid @RequestBody LessonsQuestionCreateInput input) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    LessonsCategory lessonsCategory = categoryOfScenario(scenarioId, lessonsCategoryId);
    LessonsQuestion lessonsQuestion = new LessonsQuestion();
    lessonsQuestion.setUpdateAttributes(input);
    lessonsQuestion.setCategory(lessonsCategory);
    return lessonsQuestionRepository.save(lessonsQuestion);
  }

  @PutMapping({
    SCENARIO_URI
        + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/lessons_questions/{lessonsQuestionId}",
    TENANT_SCENARIO_URI
        + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/lessons_questions/{lessonsQuestionId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  public LessonsQuestion updateScenarioLessonsQuestion(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String scenarioId,
      @PathVariable String lessonsCategoryId,
      @PathVariable String lessonsQuestionId,
      @Valid @RequestBody LessonsQuestionUpdateInput input) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    LessonsQuestion lessonsQuestion =
        questionOfCategory(scenarioId, lessonsCategoryId, lessonsQuestionId);
    lessonsQuestion.setUpdateAttributes(input);
    lessonsQuestion.setUpdated(now());
    return lessonsQuestionRepository.save(lessonsQuestion);
  }

  @DeleteMapping({
    SCENARIO_URI
        + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/lessons_questions/{lessonsQuestionId}",
    TENANT_SCENARIO_URI
        + "/{scenarioId}/lessons_categories/{lessonsCategoryId}/lessons_questions/{lessonsQuestionId}"
  })
  @AccessControl(
      resourceId = "#scenarioId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SCENARIO)
  @Transactional(rollbackFor = Exception.class)
  public void deleteScenarioLessonsQuestion(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String scenarioId,
      @PathVariable String lessonsCategoryId,
      @PathVariable String lessonsQuestionId) {
    scenarioService.findByIdInScope(ctx, scenarioId).orElseThrow(ElementNotFoundException::new);
    lessonsQuestionRepository.delete(
        questionOfCategory(scenarioId, lessonsCategoryId, lessonsQuestionId));
  }

  /** The category, only when it belongs to the given scenario. */
  private LessonsCategory categoryOfScenario(String scenarioId, String lessonsCategoryId) {
    return lessonsCategoryRepository
        .findById(lessonsCategoryId)
        .filter(
            category ->
                category.getScenario() != null && scenarioId.equals(category.getScenario().getId()))
        .orElseThrow(ElementNotFoundException::new);
  }

  /** The question, only when it belongs to the category of the path, itself in the scenario. */
  private LessonsQuestion questionOfCategory(
      String scenarioId, String lessonsCategoryId, String lessonsQuestionId) {
    return lessonsQuestionRepository
        .findById(lessonsQuestionId)
        .filter(
            question ->
                question.getCategory() != null
                    && lessonsCategoryId.equals(question.getCategory().getId())
                    && question.getCategory().getScenario() != null
                    && scenarioId.equals(question.getCategory().getScenario().getId()))
        .orElseThrow(ElementNotFoundException::new);
  }
}
