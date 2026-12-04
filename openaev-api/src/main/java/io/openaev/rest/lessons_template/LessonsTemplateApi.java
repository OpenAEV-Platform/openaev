package io.openaev.rest.lessons_template;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;
import static java.time.Instant.now;

import io.openaev.aop.AccessControl;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.LessonsTemplateCategoryRepository;
import io.openaev.database.repository.LessonsTemplateQuestionRepository;
import io.openaev.database.repository.LessonsTemplateRepository;
import io.openaev.database.specification.LessonsTemplateCategorySpecification;
import io.openaev.database.specification.LessonsTemplateQuestionSpecification;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.lessons_template.form.LessonsTemplateCategoryInput;
import io.openaev.rest.lessons_template.form.LessonsTemplateInput;
import io.openaev.rest.lessons_template.form.LessonsTemplateQuestionInput;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class LessonsTemplateApi extends RestBehavior {

  public static final String LESSON_TEMPLATE_URI = "/api/lessons_templates";
  private static final String TENANT_LESSON_TEMPLATE_URI = TENANT_PREFIX + "/lessons_templates";

  private final LessonsTemplateRepository lessonsTemplateRepository;
  private final LessonsTemplateCategoryRepository lessonsTemplateCategoryRepository;
  private final LessonsTemplateQuestionRepository lessonsTemplateQuestionRepository;
  private final TenantWriteScopeResolver writeScopeResolver;

  // -- LESSONS TEMPLATES --

  @PostMapping({LESSON_TEMPLATE_URI, TENANT_LESSON_TEMPLATE_URI})
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.LESSON_LEARNED)
  @Transactional(rollbackFor = Exception.class)
  public LessonsTemplate createLessonsTemplate(
      TxCtx ctx, @Valid @RequestBody LessonsTemplateInput input) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    LessonsTemplate lessonsTemplate = new LessonsTemplate();
    lessonsTemplate.setUpdateAttributes(input);
    lessonsTemplate.setTenant(new Tenant(tenantId));
    return lessonsTemplateRepository.save(lessonsTemplate);
  }

  @GetMapping({LESSON_TEMPLATE_URI, TENANT_LESSON_TEMPLATE_URI})
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.LESSON_LEARNED)
  // TxCtx is resolved from the request and applied by the transaction aspect; it scopes this read
  // to the caller's tenants. The handler does not use it directly.
  public Iterable<LessonsTemplate> lessonsTemplates(TxCtx ctx) {
    return fromIterable(lessonsTemplateRepository.findAll()).stream().toList();
  }

  @PostMapping({LESSON_TEMPLATE_URI + "/search", TENANT_LESSON_TEMPLATE_URI + "/search"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.LESSON_LEARNED)
  public Page<LessonsTemplate> lessonsTemplates(
      TxCtx ctx, @RequestBody @Valid SearchPaginationInput searchPaginationInput) {
    return buildPaginationJPA(
        this.lessonsTemplateRepository::findAll, searchPaginationInput, LessonsTemplate.class);
  }

  @PutMapping({
    LESSON_TEMPLATE_URI + "/{lessonsTemplateId}",
    TENANT_LESSON_TEMPLATE_URI + "/{lessonsTemplateId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.LESSON_LEARNED)
  public LessonsTemplate updateLessonsTemplate(
      TxCtx ctx,
      @PathVariable String lessonsTemplateId,
      @Valid @RequestBody LessonsTemplateInput input) {
    LessonsTemplate lessonsTemplate =
        lessonsTemplateRepository
            .findById(lessonsTemplateId)
            .orElseThrow(ElementNotFoundException::new);
    lessonsTemplate.setUpdateAttributes(input);
    lessonsTemplate.setUpdated(now());
    return lessonsTemplateRepository.save(lessonsTemplate);
  }

  @DeleteMapping({
    LESSON_TEMPLATE_URI + "/{lessonsTemplateId}",
    TENANT_LESSON_TEMPLATE_URI + "/{lessonsTemplateId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.LESSON_LEARNED)
  public void deleteLessonsTemplate(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String lessonsTemplateId) {
    lessonsTemplateRepository.deleteById(lessonsTemplateId);
  }

  // -- LESSONS TEMPLATES CATEGORIES --

  public static final String LESSON_CATEGORY_URI =
      LESSON_TEMPLATE_URI + "/{lessonsTemplateId}/lessons_template_categories";
  private static final String TENANT_LESSON_CATEGORY_URI =
      TENANT_LESSON_TEMPLATE_URI + "/{lessonsTemplateId}/lessons_template_categories";

  @PostMapping({LESSON_CATEGORY_URI, TENANT_LESSON_CATEGORY_URI})
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.LESSON_LEARNED)
  @Transactional(rollbackFor = Exception.class)
  public LessonsTemplateCategory createLessonsTemplateCategory(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String lessonsTemplateId,
      @Valid @RequestBody LessonsTemplateCategoryInput input) {
    LessonsTemplate lessonsTemplate = templateInScope(lessonsTemplateId);
    LessonsTemplateCategory lessonsTemplateCategory = new LessonsTemplateCategory();
    lessonsTemplateCategory.setUpdateAttributes(input);
    lessonsTemplateCategory.setTemplate(lessonsTemplate);
    return lessonsTemplateCategoryRepository.save(lessonsTemplateCategory);
  }

  @GetMapping({LESSON_CATEGORY_URI, TENANT_LESSON_CATEGORY_URI})
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.LESSON_LEARNED)
  public Iterable<LessonsTemplateCategory> lessonsTemplateCategories(
      TxCtx ctx, @PathVariable String lessonsTemplateId) {
    templateInScope(lessonsTemplateId);
    return lessonsTemplateCategoryRepository.findAll(
        LessonsTemplateCategorySpecification.fromTemplate(lessonsTemplateId));
  }

  @PutMapping({
    LESSON_CATEGORY_URI + "/{lessonsTemplateCategoryId}",
    TENANT_LESSON_CATEGORY_URI + "/{lessonsTemplateCategoryId}"
  })
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.LESSON_LEARNED)
  @Transactional(rollbackFor = Exception.class)
  public LessonsTemplateCategory updateLessonsTemplateCategory(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String lessonsTemplateId,
      @PathVariable String lessonsTemplateCategoryId,
      @Valid @RequestBody LessonsTemplateCategoryInput input) {
    LessonsTemplateCategory lessonsTemplateCategory =
        categoryOfTemplate(lessonsTemplateId, lessonsTemplateCategoryId);
    lessonsTemplateCategory.setUpdateAttributes(input);
    lessonsTemplateCategory.setUpdated(now());
    return lessonsTemplateCategoryRepository.save(lessonsTemplateCategory);
  }

  @DeleteMapping({
    LESSON_CATEGORY_URI + "/{lessonsTemplateCategoryId}",
    TENANT_LESSON_CATEGORY_URI + "/{lessonsTemplateCategoryId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.LESSON_LEARNED)
  public void deleteLessonsTemplateCategory(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String lessonsTemplateId,
      @PathVariable String lessonsTemplateCategoryId) {
    lessonsTemplateCategoryRepository.delete(
        categoryOfTemplate(lessonsTemplateId, lessonsTemplateCategoryId));
  }

  // -- LESSONS TEMPLATES QUESTIONS --

  @GetMapping({
    LESSON_TEMPLATE_URI + "/{lessonsTemplateId}/lessons_template_questions",
    TENANT_LESSON_TEMPLATE_URI + "/{lessonsTemplateId}/lessons_template_questions"
  })
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.LESSON_LEARNED)
  public Iterable<LessonsTemplateQuestion> lessonsTemplateQuestions(
      TxCtx ctx, @PathVariable String lessonsTemplateId) {
    templateInScope(lessonsTemplateId);
    return lessonsTemplateCategoryRepository
        .findAll(LessonsTemplateCategorySpecification.fromTemplate(lessonsTemplateId))
        .stream()
        .flatMap(
            lessonsTemplateCategory ->
                lessonsTemplateQuestionRepository
                    .findAll(
                        LessonsTemplateQuestionSpecification.fromCategory(
                            lessonsTemplateCategory.getId()))
                    .stream())
        .toList();
  }

  public static final String LESSON_QUESTION_URI =
      LESSON_CATEGORY_URI + "/{lessonsTemplateCategoryId}/lessons_template_questions";
  private static final String TENANT_LESSON_QUESTION_URI =
      TENANT_LESSON_CATEGORY_URI + "/{lessonsTemplateCategoryId}/lessons_template_questions";

  @PostMapping({LESSON_QUESTION_URI, TENANT_LESSON_QUESTION_URI})
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.LESSON_LEARNED)
  public LessonsTemplateQuestion createLessonsTemplateQuestion(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String lessonsTemplateId,
      @PathVariable String lessonsTemplateCategoryId,
      @Valid @RequestBody LessonsTemplateQuestionInput input) {
    LessonsTemplateCategory lessonsTemplateCategory =
        categoryOfTemplate(lessonsTemplateId, lessonsTemplateCategoryId);
    LessonsTemplateQuestion lessonsTemplateQuestion = new LessonsTemplateQuestion();
    lessonsTemplateQuestion.setUpdateAttributes(input);
    lessonsTemplateQuestion.setCategory(lessonsTemplateCategory);
    return lessonsTemplateQuestionRepository.save(lessonsTemplateQuestion);
  }

  @GetMapping({LESSON_QUESTION_URI, TENANT_LESSON_QUESTION_URI})
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.LESSON_LEARNED)
  public Iterable<LessonsTemplateQuestion> lessonsTemplateCategoryQuestions(
      TxCtx ctx,
      @PathVariable String lessonsTemplateId,
      @PathVariable String lessonsTemplateCategoryId) {
    LessonsTemplateCategory lessonsTemplateCategory =
        categoryOfTemplate(lessonsTemplateId, lessonsTemplateCategoryId);
    return lessonsTemplateQuestionRepository.findAll(
        LessonsTemplateQuestionSpecification.fromCategory(lessonsTemplateCategory.getId()));
  }

  @PutMapping({
    LESSON_QUESTION_URI + "/{lessonsTemplateQuestionId}",
    TENANT_LESSON_QUESTION_URI + "/{lessonsTemplateQuestionId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.LESSON_LEARNED)
  public LessonsTemplateQuestion updateLessonsTemplateQuestion(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String lessonsTemplateId,
      @PathVariable String lessonsTemplateCategoryId,
      @PathVariable String lessonsTemplateQuestionId,
      @Valid @RequestBody LessonsTemplateQuestionInput input) {
    LessonsTemplateQuestion lessonsTemplateQuestion =
        questionOfCategory(lessonsTemplateId, lessonsTemplateCategoryId, lessonsTemplateQuestionId);
    lessonsTemplateQuestion.setUpdateAttributes(input);
    lessonsTemplateQuestion.setUpdated(now());
    return lessonsTemplateQuestionRepository.save(lessonsTemplateQuestion);
  }

  @DeleteMapping({
    LESSON_QUESTION_URI + "/{lessonsTemplateQuestionId}",
    TENANT_LESSON_QUESTION_URI + "/{lessonsTemplateQuestionId}"
  })
  @Transactional
  @AccessControl(
      resourceId = "#lessonsTemplateId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.LESSON_LEARNED)
  public void deleteLessonsTemplateQuestion(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String lessonsTemplateId,
      @PathVariable String lessonsTemplateCategoryId,
      @PathVariable String lessonsTemplateQuestionId) {
    lessonsTemplateQuestionRepository.delete(
        questionOfCategory(
            lessonsTemplateId, lessonsTemplateCategoryId, lessonsTemplateQuestionId));
  }

  private LessonsTemplate templateInScope(String lessonsTemplateId) {
    return lessonsTemplateRepository
        .findById(lessonsTemplateId)
        .orElseThrow(ElementNotFoundException::new);
  }

  /** The category, only when it belongs to a template of the request's scope. */
  private LessonsTemplateCategory categoryOfTemplate(
      String lessonsTemplateId, String lessonsTemplateCategoryId) {
    templateInScope(lessonsTemplateId);
    return lessonsTemplateCategoryRepository
        .findByIdAndTemplateId(lessonsTemplateCategoryId, lessonsTemplateId)
        .orElseThrow(ElementNotFoundException::new);
  }

  /** The question, only when it belongs to the category of the path, itself in the template. */
  private LessonsTemplateQuestion questionOfCategory(
      String lessonsTemplateId,
      String lessonsTemplateCategoryId,
      String lessonsTemplateQuestionId) {
    templateInScope(lessonsTemplateId);
    return lessonsTemplateQuestionRepository
        .findByIdAndCategoryIdAndTemplateId(
            lessonsTemplateQuestionId, lessonsTemplateCategoryId, lessonsTemplateId)
        .orElseThrow(ElementNotFoundException::new);
  }
}
