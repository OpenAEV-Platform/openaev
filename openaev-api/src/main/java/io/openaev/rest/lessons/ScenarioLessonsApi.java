package io.openaev.rest.lessons;

import static io.openaev.api.lessons.LessonsMapper.toQuestion;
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
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.lessons.form.*;
import io.openaev.service.LessonsService;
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
  private final LessonsService lessonsService;
  private final LessonsTemplateRepository lessonsTemplateRepository;
  private final LessonsCategoryRepository lessonsCategoryRepository;
  private final LessonsQuestionRepository lessonsQuestionRepository;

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
    return hydrateForResponse(lessonsService.categoriesOfScenario(ctx, scenarioId));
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
    return hydrateForResponse(
        lessonsService.updateCategoryOfScenario(ctx, scenarioId, lessonsCategoryId, input));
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
    lessonsService.deleteCategoryOfScenario(ctx, scenarioId, lessonsCategoryId);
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
    return hydrateForResponse(
        lessonsService.updateTeamsOfScenarioCategory(
            ctx, scenarioId, lessonsCategoryId, input.getTeamIds()));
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
    return lessonsService.questionsOfScenario(ctx, scenarioId);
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
    return lessonsService.questionsOfScenarioCategory(ctx, scenarioId, lessonsCategoryId);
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
    return lessonsService.createQuestionOfScenarioCategory(
        ctx, scenarioId, lessonsCategoryId, toQuestion(input));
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
