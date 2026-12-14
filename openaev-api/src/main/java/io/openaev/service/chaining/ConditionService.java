package io.openaev.service.chaining;

import static io.openaev.api.chaining.ConditionMapper.resolveMappingType;
import static io.openaev.utils.JsonUtils.gson;

import io.openaev.api.chaining.ConditionMapper;
import io.openaev.api.chaining.dto.ConditionCreateInput;
import io.openaev.api.chaining.dto.EventInput;
import io.openaev.api.chaining.dto.EventOutput;
import io.openaev.database.model.*;
import io.openaev.database.repository.ConditionRepository;
import io.openaev.database.repository.StepConditionRow;
import io.openaev.database.repository.StepRepository;
import io.openaev.database.repository.WorkflowRepository;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ChainingException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.utils.ConditionKeyTypesUtils;
import io.openaev.utils.ConditionUtils;
import io.openaev.validator.primitive.PrimitiveFormatValidator;
import jakarta.persistence.EntityNotFoundException;
import java.time.Instant;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@AllArgsConstructor
@Slf4j
@Transactional(rollbackFor = Exception.class)
public class ConditionService {
  private static final String OPTIONAL_MISSING_SOURCE_KEY = "OPTIONAL_MISSING";

  private final WorkflowStateService workflowStateService;

  private final ConditionUtils conditionUtils;

  private final ConditionRepository conditionRepository;
  private final StepRepository stepRepository;
  private final WorkflowRepository workflowRepository;
  private final MarkingDefinitionService markingDefinitionService;
  private final PreviewFeatureService previewFeatureService;

  /** Lets a filter read every value, whatever its marking. */
  private static final Predicate<MarkingPaths> ADMIT_ALL = marking -> true;

  // -- CONDITION TREE CREATE --

  /**
   * Creates a condition tree from an {@link EventInput} payload.
   *
   * <p>The frontend payload is named event, but it is persisted as conditions only: one root
   * condition (AND/OR) carrying name/description and child conditions linked by parent ID.
   *
   * @param input the condition-tree creation payload
   * @return the persisted root {@link Condition}
   */
  public Condition createConditionTree(EventInput input) {
    if (input == null) {
      throw new BadRequestException("Input must not be null");
    }
    List<ConditionCreateInput> conditionInputs = input.getConditions();
    if (conditionInputs == null || conditionInputs.isEmpty()) {
      throw new BadRequestException("At least one condition is required");
    }
    validateConditionInputKeyTypes(conditionInputs);
    ConditionCreateInput rootInput = findRootConditionInput(conditionInputs);

    assertLogicMapEditable(input.getWorkflowId());

    Condition root =
        Condition.builder()
            .workflowId(input.getWorkflowId())
            .tenant(workflowTenant(input.getWorkflowId()))
            .name(input.getName())
            .description(input.getDescription())
            .type(rootInput.getType())
            .keyTypes(resolveInputKeyTypes(rootInput))
            .mappingType(resolveMappingType(rootInput))
            .build();

    return persistConditionTree(
        conditionInputs,
        root,
        rootInput,
        (childInput, parent) -> {
          Condition child = ConditionMapper.toCondition(childInput, parent);
          child.setWorkflowId(input.getWorkflowId());
          return child;
        },
        (condition, isRoot) -> {
          if (isRoot) {
            linkStepsToRoot(condition, input.getStepIds());
          }
        },
        null);
  }

  /**
   * The tenant of an event's workflow. An event linked to no step has no other parent to take its
   * tenant from, so a blank id is legitimate and returns null.
   *
   * <p>An id that is given but names no workflow is refused here, as a 404. Letting it through
   * returns null, and the tenant derivation then throws on persist, which turns a bad request into
   * a 500.
   */
  private Tenant workflowTenant(String workflowId) {
    if (workflowId == null || workflowId.isBlank()) {
      return null;
    }
    // orElseThrow on the workflow, not on its tenant: Optional.map collapses a workflow that
    // exists with no tenant into an empty Optional, which would report a missing row as a 404.
    return workflowRepository
        .findById(workflowId)
        .orElseThrow(() -> new EntityNotFoundException("Workflow not found: " + workflowId))
        .getTenant();
  }

  /**
   * Rejects a logic-map mutation when the workflow's owning simulation is no longer editable (not
   * SCHEDULED). No-op for scenario-owned workflows or unknown/blank workflow ids. See ADR-005.
   */
  private void assertLogicMapEditable(String workflowId) {
    if (workflowId == null || workflowId.isBlank()) {
      return;
    }
    workflowRepository.findById(workflowId).ifPresent(WorkflowEditability::assertLogicMapEditable);
  }

  /**
   * Creates a condition tree from a flat list of {@link ConditionCreateInput} using custom
   * factories.
   *
   * <p>This overload is used by {@link StepService#stepConditionTemplate} where conditions are
   * created inline on a step template rather than via the Event API.
   *
   * @param conditionInputs flat list of condition inputs (root and children)
   * @param rootFactory creates the root {@link Condition} from the root input
   * @param childFactory creates a child {@link Condition} from input and resolved parent
   * @param linkCondition optional callback to link each condition (a root flag distinguishes root
   *     from child)
   * @param afterRootSaved optional callback invoked after the root is persisted
   */
  public void createConditionTree(
      List<ConditionCreateInput> conditionInputs,
      java.util.function.Function<ConditionCreateInput, Condition> rootFactory,
      BiFunction<ConditionCreateInput, Condition, Condition> childFactory,
      BiConsumer<Condition, Boolean> linkCondition,
      Consumer<Condition> afterRootSaved) {
    if (conditionInputs == null || conditionInputs.isEmpty()) {
      throw new BadRequestException("At least one condition is required");
    }
    validateConditionInputKeyTypes(conditionInputs);
    List<ConditionCreateInput> rootInputs = findRootConditionInputs(conditionInputs);

    // Allow one event/filter root plus any number of mapper roots.
    // In chaining, mapper conditions are independent root mappings.
    if (rootInputs.size() > 1) {
      long nonMapperRootCount =
          rootInputs.stream().filter(r -> r.getType() != ConditionType.MAPPER).count();
      if (nonMapperRootCount > 1) {
        throw new IllegalArgumentException(
            "New step (TEMPLATE): Only 1 condition can be first parent");
      }
    }

    for (ConditionCreateInput rootInput : rootInputs) {
      Condition root = rootFactory.apply(rootInput);

      if (root == null) {
        throw new BadRequestException("Root condition must not be null");
      }

      persistConditionTree(
          conditionInputs, root, rootInput, childFactory, linkCondition, afterRootSaved);
    }
  }

  /**
   * Persists a condition tree in parent-before-children order.
   *
   * <p>The root condition is persisted first, then child conditions are saved level by level.
   */
  private Condition persistConditionTree(
      List<ConditionCreateInput> conditionInputs,
      Condition root,
      ConditionCreateInput rootInput,
      BiFunction<ConditionCreateInput, Condition, Condition> childFactory,
      BiConsumer<Condition, Boolean> linkCondition,
      Consumer<Condition> afterRootSaved) {

    if (conditionInputs == null || conditionInputs.isEmpty() || root == null || rootInput == null) {
      throw new BadRequestException("At least one condition is required");
    }

    if (childFactory == null) {
      throw new BadRequestException("Child factory must not be null");
    }

    if (linkCondition != null) {
      linkCondition.accept(root, true);
    }

    root = conditionRepository.save(root);

    if (afterRootSaved != null) {
      afterRootSaved.accept(root);
    }

    // Keep track of temp ids -> persisted entities
    Map<String, Condition> savedConditionsByTemporaryId = new HashMap<>();
    savedConditionsByTemporaryId.put(rootInput.getTemporaryId(), root);

    // Group children by parent temporary id
    Map<String, List<ConditionCreateInput>> childrenByParentTemporaryId =
        conditionInputs.stream()
            .filter(condition -> condition.getTemporaryIdConditionParent() != null)
            .collect(Collectors.groupingBy(ConditionCreateInput::getTemporaryIdConditionParent));

    // BFS traversal
    Queue<String> queue = new LinkedList<>();
    queue.add(rootInput.getTemporaryId());

    while (!queue.isEmpty()) {
      String currentTemporaryId = queue.poll();

      List<ConditionCreateInput> children =
          childrenByParentTemporaryId.getOrDefault(currentTemporaryId, Collections.emptyList());

      for (ConditionCreateInput childInput : children) {
        Condition parent =
            savedConditionsByTemporaryId.get(childInput.getTemporaryIdConditionParent());

        if (parent == null) {
          throw new BadRequestException(
              "Parent condition not found for temporary id: "
                  + childInput.getTemporaryIdConditionParent());
        }

        Condition child = childFactory.apply(childInput, parent);

        if (child == null) {
          throw new BadRequestException("Child condition must not be null");
        }

        if (linkCondition != null) {
          linkCondition.accept(child, false);
        }

        child = conditionRepository.save(child);

        // Keep the in-memory graph consistent for API mapping/tests.
        if (parent.getConditionChildren() == null) {
          parent.setConditionChildren(new ArrayList<>());
        }
        parent.getConditionChildren().add(child);

        savedConditionsByTemporaryId.put(childInput.getTemporaryId(), child);
        queue.add(childInput.getTemporaryId());
      }
    }

    return root;
  }

  // -- CONDITION TREE UPDATE --

  /**
   * Replaces an existing condition tree: updates root metadata and rebuilds child conditions.
   *
   * @param conditionRootId the root condition ID to update
   * @param input the updated condition-tree payload
   * @return the updated root {@link Condition}
   */
  @Transactional(rollbackFor = Exception.class)
  public Condition updateConditionTree(String conditionRootId, EventInput input) {
    if (input == null) {
      throw new BadRequestException("Input must not be null");
    }

    List<ConditionCreateInput> conditionInputs = input.getConditions();
    if (conditionInputs == null || conditionInputs.isEmpty()) {
      throw new BadRequestException("At least one condition is required");
    }
    validateConditionInputKeyTypes(conditionInputs);
    Condition root = findConditionRootById(conditionRootId);
    ConditionCreateInput rootInput = findRootConditionInput(conditionInputs);

    assertLogicMapEditable(root.getWorkflowId());
    if (!Objects.equals(root.getWorkflowId(), input.getWorkflowId())) {
      assertLogicMapEditable(input.getWorkflowId());
    }

    root.setName(input.getName());
    root.setDescription(input.getDescription());
    root.setWorkflowId(input.getWorkflowId());
    root.setType(rootInput.getType());
    root.setKeyTypes(resolveInputKeyTypes(rootInput));
    root.setMappingType(resolveMappingType(rootInput));

    if (root.getConditionChildren() != null) {
      root.getConditionChildren().clear();
    }

    // Only clear step links if stepIds is explicitly provided (non-null);
    // null means "preserve existing links" (frontend may not send step_ids on simple edits)
    boolean hasExplicitStepIds = input.getStepIds() != null;
    if (hasExplicitStepIds && root.getConditionSteps() != null) {
      root.getConditionSteps().clear();
    }

    return persistConditionTree(
        conditionInputs,
        root,
        rootInput,
        (childInput, parent) -> {
          Condition child = ConditionMapper.toCondition(childInput, parent);
          child.setWorkflowId(input.getWorkflowId());
          return child;
        },
        (condition, isRoot) -> {
          if (isRoot && hasExplicitStepIds) {
            linkStepsToRoot(condition, input.getStepIds());
          }
        },
        null);
  }

  // -- CONDITION TREE GET --

  /**
   * Finds a condition tree root by its ID.
   *
   * @param conditionRootId the root condition ID
   * @return the root {@link Condition}
   */
  @Transactional(readOnly = true)
  public Condition findConditionRootById(String conditionRootId) {
    Condition condition =
        conditionRepository
            .findById(conditionRootId)
            .orElseThrow(
                () -> new EntityNotFoundException("Condition root not found: " + conditionRootId));
    if (condition.getConditionParent() != null) {
      throw new EntityNotFoundException("Condition root not found: " + conditionRootId);
    }
    return condition;
  }

  private Condition findConditionRootById(String conditionRootId, String tenantId) {
    Condition condition =
        conditionRepository
            .findByIdAndTenantId(conditionRootId, tenantId)
            .orElseThrow(
                () -> new EntityNotFoundException("Condition root not found: " + conditionRootId));
    if (condition.getConditionParent() != null) {
      throw new EntityNotFoundException("Condition root not found: " + conditionRootId);
    }
    return condition;
  }

  /**
   * Finds a condition by id, returning {@code null} instead of throwing when no condition has that
   * id (unlike {@link #findConditionRootById}, which throws). It returns whatever condition carries
   * the id REGARDLESS of its position in the tree - a root or a child leaf alike - and never
   * inspects root-ness; deciding whether the condition is acceptable (a root, an AND/OR event, on
   * the right workflow, ...) is left entirely to the caller. Used by callers that VALIDATE an
   * untrusted, caller-supplied condition id (e.g. an autonomous step's {@code event_id}) and
   * produce their own precise error rather than a generic not-found.
   *
   * @param conditionId the condition id to look up
   * @return the condition (root or child), or {@code null} when no condition has that id
   */
  @Transactional(readOnly = true)
  public Condition findConditionByIdOrNull(String conditionId) {
    if (conditionId == null || conditionId.isBlank()) {
      return null;
    }
    return conditionRepository.findById(conditionId).orElse(null);
  }

  /**
   * Returns all condition tree roots for a given workflow (conditions with no parent).
   *
   * @param workflowId the workflow identifier
   * @return list of root conditions for that workflow
   */
  @Transactional(readOnly = true)
  public List<Condition> findNonMapperConditionsByWorkflowId(String workflowId) {
    return conditionRepository.findAllByWorkflowIdAndConditionParentIsNullAndTypeNot(
        workflowId, ConditionType.MAPPER);
  }

  /**
   * Returns all non-MAPPER conditions (roots AND descendants) for a given workflow.
   *
   * @param workflowId the workflow identifier
   * @return flat list of all non-MAPPER conditions belonging to the workflow
   */
  @Transactional(readOnly = true)
  public List<Condition> findAllNonMapperConditionsByWorkflowId(String workflowId) {
    return conditionRepository.findAllByWorkflowIdAndTypeNot(workflowId, ConditionType.MAPPER);
  }

  /**
   * Returns complete event outputs for a workflow, with full condition trees resolved from a flat
   * query. This avoids reliance on lazy-loaded {@code conditionChildren} collections, which may not
   * be initialized in a cold read transaction.
   *
   * @param workflowId the workflow identifier
   * @return list of fully populated {@link EventOutput} DTOs
   */
  @Transactional(readOnly = true)
  public List<EventOutput> findEventsByWorkflowId(String workflowId) {
    List<Condition> all =
        conditionRepository.findAllByWorkflowIdAndTypeNot(workflowId, ConditionType.MAPPER);

    // Index children by parent id for O(1) lookups
    Map<String, List<Condition>> childrenByParentId = new HashMap<>();
    for (Condition c : all) {
      Condition parent = c.getConditionParent();
      if (parent != null) {
        childrenByParentId.computeIfAbsent(parent.getId(), k -> new ArrayList<>()).add(c);
      }
    }

    List<Condition> roots = all.stream().filter(c -> c.getConditionParent() == null).toList();

    List<EventOutput> events = new ArrayList<>();
    for (Condition root : roots) {
      List<Condition> subtree = new ArrayList<>();
      collectSubtree(root, childrenByParentId, subtree);
      events.add(ConditionMapper.toOutput(root, subtree));
    }
    return events;
  }

  private static void collectSubtree(
      Condition node, Map<String, List<Condition>> childrenByParentId, List<Condition> acc) {
    acc.add(node);
    List<Condition> children = childrenByParentId.get(node.getId());
    if (children != null) {
      for (Condition child : children) {
        collectSubtree(child, childrenByParentId, acc);
      }
    }
  }

  /**
   * Returns all persisted conditions across workflows.
   *
   * @return list of all conditions
   */
  @Transactional(readOnly = true)
  public List<Condition> findAll() {
    return conditionRepository.findAll();
  }

  // -- CONDITION TREE DELETE --

  /**
   * Deletes a condition tree root and all its children (cascade).
   *
   * @param conditionRootId the root condition ID
   */
  public void deleteConditionTree(String conditionRootId) {
    if (conditionRootId == null || conditionRootId.isBlank()) {
      throw new BadRequestException("conditionRootId must not be null or blank");
    }

    Condition condition =
        conditionRepository
            .findById(conditionRootId)
            .orElseThrow(
                () -> new EntityNotFoundException("Condition not found: " + conditionRootId));
    assertLogicMapEditable(condition.getWorkflowId());
    conditionRepository.deleteById(conditionRootId);
  }

  /**
   * Deletes conditions linked to a given step. Rules: - Always remove the current condition-step
   * link for this step. - Delete the condition only if, after unlinking, it has no more
   * condition-step links and no children.
   *
   * @param stepId step identifier
   */
  public void deleteAllConditionsByStepId(String stepId) {
    deleteAllConditionsByStepId(stepId, List.of());
  }

  /**
   * Deletes conditions linked to a given step, excluding specific condition IDs. Rules: - Always
   * remove the current condition-step link for this step. - Delete the condition only if, after
   * unlinking, it has no more condition-step links and no children. - Conditions whose IDs are in
   * {@code excludedConditionIds}, and every descendant of those, are left completely untouched: not
   * unlinked, not saved, not deleted.
   *
   * @param stepId step identifier
   * @param excludedConditionIds root condition IDs to preserve, subtree included
   */
  public void deleteAllConditionsByStepId(String stepId, List<String> excludedConditionIds) {
    List<Condition> conditions = findAllConditionsByStepId(stepId);
    if (conditions.isEmpty()) {
      return;
    }

    // Null entries are dropped defensively: the caller's list is API input.
    Set<String> excluded =
        excludedConditionIds == null
            ? Set.of()
            : excludedConditionIds.stream().filter(Objects::nonNull).collect(Collectors.toSet());

    for (Condition condition : conditions) {
      // A preserved condition is left completely untouched, subtree included. Its children are
      // linked to this step too - createConditionTree links every node of an event's tree, the root
      // with is_root=true and the leaves with is_root=false - while the caller only ever names the
      // ROOT ids it keeps. Unlinking a leaf and then deleting it (it has no other link and no
      // children of its own) left the surviving parent referencing a deleted instance, and the step
      // merge that follows failed the whole save with ObjectDeletedException.
      if (isPreserved(condition, excluded)) {
        continue;
      }

      unlinkFromStep(condition, stepId);
      Condition persisted = conditionRepository.save(condition);

      boolean hasNoStepLinks =
          persisted.getConditionSteps() == null || persisted.getConditionSteps().isEmpty();
      boolean hasNoChildren =
          persisted.getConditionChildren() == null || persisted.getConditionChildren().isEmpty();
      if (hasNoStepLinks && hasNoChildren) {
        conditionRepository.delete(persisted);
      }
    }
  }

  /**
   * Whether the condition is named in the excluded ids, or descends from a condition that is, so
   * preserving a condition preserves the whole tree hanging off it.
   *
   * <p>Callers name the ROOT conditions they keep (a step's {@code step_condition_ids}), but an
   * event's leaves are separate rows linked to the same step, so preservation has to be derived by
   * walking up the parent chain rather than trusted from the input. The walk stays on entities
   * already in the persistence context (every node of a linked tree is linked to the step itself,
   * and reading a lazy parent's id does not initialize its proxy), so no per-node repository lookup
   * is needed. The visited set makes the walk terminate even on a corrupted parent chain forming a
   * cycle.
   */
  private boolean isPreserved(Condition condition, Set<String> excludedConditionIds) {
    if (excludedConditionIds.isEmpty()) {
      return false;
    }
    Set<String> visited = new HashSet<>();
    for (Condition current = condition;
        current != null && current.getId() != null && visited.add(current.getId());
        current = current.getConditionParent()) {
      if (excludedConditionIds.contains(current.getId())) {
        return true;
      }
    }
    return false;
  }

  /**
   * Deletes EVERY condition belonging to a workflow: root event/trigger trees, their children, and
   * step-scoped MAPPER conditions alike (children and step links cascade from the roots).
   *
   * <p>The condition-side complement of a full step wipe. Per-step cleanup ({@link
   * #deleteAllConditionsByStepId(String)}) only deletes a condition once it has no more step links
   * AND no children, so an event/trigger tree - a root condition with children - always survived a
   * "reset everything" pass and lingered as an orphan on the logic map after the steps were gone.
   * Used by the autonomous rebuild/reset paths; deliberately skips the logic-map editability
   * assertion because those paths reset workflows that may still be flagged keep-alive.
   *
   * @param workflowId the workflow whose conditions must all be removed
   */
  public void deleteAllConditionsByWorkflowId(String workflowId) {
    if (workflowId == null || workflowId.isBlank()) {
      return;
    }
    List<Condition> roots =
        conditionRepository.findAllByWorkflowIdAndConditionParentIsNull(workflowId);
    if (!roots.isEmpty()) {
      conditionRepository.deleteAll(roots);
    }
  }

  // -- CONDITION PERSISTENCE HELPERS --

  /**
   * Saves a condition.
   *
   * @param condition condition to persist
   * @return the saved condition
   */
  public Condition saveCondition(Condition condition) {
    return conditionRepository.save(condition);
  }

  /**
   * Saves multiple conditions.
   *
   * @param conditions conditions to persist
   * @return the saved conditions
   */
  public List<Condition> saveAllConditions(List<Condition> conditions) {
    return conditionRepository.saveAll(conditions);
  }

  /**
   * Retrieves all conditions associated with a step.
   *
   * @param stepId step identifier
   * @return list of conditions linked to the step
   */
  @Transactional(readOnly = true)
  public List<Condition> findAllConditionsByStepId(String stepId) {
    return conditionRepository.findAllLinkedToStepId(stepId);
  }

  /**
   * Batched variant of {@link #findAllConditionsByStepId(String)}: retrieves the conditions linked
   * to any of the given steps in a single query and groups them by step id, so callers iterating
   * over many steps (e.g. launch validation over a workflow's templates) avoid an N+1 pattern.
   *
   * @param stepIds step identifiers
   * @return conditions grouped by step id; steps without conditions are absent from the map
   */
  @Transactional(readOnly = true)
  public Map<String, List<Condition>> findAllConditionsByStepIds(Set<String> stepIds) {
    if (stepIds == null || stepIds.isEmpty()) {
      return Map.of();
    }
    return conditionRepository.findAllLinkedToStepIdIn(stepIds).stream()
        .collect(
            Collectors.groupingBy(
                StepConditionRow::stepTemplateId,
                Collectors.mapping(StepConditionRow::condition, Collectors.toList())));
  }

  // -- CONDITION EVALUATION --

  /**
   * Evaluates all conditions for a step template and returns valid ones for execution.
   *
   * @param nextStepTemplateToExecute the step to evaluate
   * @param input input data for the step
   * @param workflowRun the running workflow
   * @return valid conditions, empty list if none required, or null if execution should be deferred
   */
  public List<ConditionService.ExecutionBatch> checkCondition(
      Step nextStepTemplateToExecute, Workflow workflowRun, String input) throws ChainingException {

    List<Condition> conditionTemplate =
        findAllConditionsByStepId(nextStepTemplateToExecute.getId());

    // No condition means direct execution:
    if (conditionTemplate == null || conditionTemplate.isEmpty()) {
      return List.of(new ExecutionBatch(input, new ArrayList<>(), null));
    }

    // DEPEND_ON CONDITIONS
    // Evaluate dependency conditions: verify that the referenced step template has been
    // executed at least once in the current workflow run before allowing this step to proceed.
    List<Condition> dependOnConditions =
        conditionTemplate.stream().filter(conditionUtils::isDependOnCondition).toList();

    if (!dependOnConditions.isEmpty()) {
      if (!evaluateDependOnConditions(dependOnConditions, workflowRun)) {
        log.debug(
            "[Chaining] Depend-on conditions not satisfied for step template {}",
            nextStepTemplateToExecute.getId());
        return Collections.emptyList();
      }
    }

    // FILTER CONDITIONS
    // Evaluate filter conditions against the current input AND the finding state (global state).
    // If another action produced a parameter needed by the filter, we look it up
    // in the workflow state pool.
    List<Condition> filterConditions =
        conditionTemplate.stream().filter(conditionUtils::isFilterCondition).toList();

    // A filter is a gate on "any value of this key": the step also holds the marking of the values
    // that open it, the lowest levels that are enough (see lowestFilterMarkings).
    List<MarkingPaths> filterMarkingOut = new ArrayList<>();
    if (!filterConditions.isEmpty()) {
      if (!evaluateFilterConditions(
          filterConditions, workflowRun, nextStepTemplateToExecute, filterMarkingOut)) {
        log.debug(
            "[Chaining] Filter conditions not satisfied for step template {}",
            nextStepTemplateToExecute.getId());
        return Collections.emptyList();
      }
    }

    MarkingPaths filterMarkings =
        filterMarkingOut.isEmpty() ? MarkingPaths.UNMARKED : filterMarkingOut.getFirst();

    // MAPPER CONDITIONS
    List<Condition> mapperConditions =
        conditionTemplate.stream().filter(conditionUtils::isMapperCondition).toList();

    // No mapper means direct execution with the original input
    if (mapperConditions.isEmpty()) {
      return List.of(
          new ExecutionBatch(
              ChainingMarkings.addToJson(input, filterMarkings), new ArrayList<>(), null));
    }

    return withFilterMarkings(
        prepareInputsForStepExecution(nextStepTemplateToExecute, workflowRun, mapperConditions),
        filterMarkings,
        workflowRun);
  }

  /**
   * The batches, each holding {@code filterMarkings} too, without the paths another path of the
   * same batch makes redundant: joining the markings of several values repeats their paths.
   */
  private List<ExecutionBatch> withFilterMarkings(
      List<ExecutionBatch> batches, MarkingPaths filterMarkings, Workflow workflowRun) {
    List<MarkingPaths> markings =
        batches.stream()
            .map(batch -> ChainingMarkings.fromJson(batch.inputString()).and(filterMarkings))
            .toList();
    List<String> ids = ChainingMarkings.union(markings.stream().map(MarkingPaths::ids).toList());
    if (ids.isEmpty()) {
      return batches;
    }
    Map<String, MarkingDefinition> definitions =
        markingDefinitionService.findAllByIds(ids, workflowRun.getTenant().getId()).stream()
            .collect(Collectors.toMap(MarkingDefinition::getId, definition -> definition));
    return IntStream.range(0, batches.size())
        .mapToObj(
            index -> {
              ExecutionBatch batch = batches.get(index);
              return new ExecutionBatch(
                  ChainingMarkings.replaceInJson(
                      batch.inputString(),
                      ChainingMarkings.reduce(definitions, markings.get(index))),
                  batch.usedMappers(),
                  batch.hash());
            })
        .toList();
  }

  /**
   * Evaluates all DEPEND_ON conditions for a step.
   *
   * <p>Each DEPEND_ON condition references a step template ID in its value. The condition is
   * satisfied if and only if that step template has run in the given workflow run and every one of
   * its run steps has ended ({@link StepStatus#END}), in success or in error: none is still {@code
   * READY} or {@code RUN}, and no target of it waits in the delay queue (held back by the rate
   * limit). A step that depends on another therefore starts once the other has finished on every
   * target, not as soon as it was launched.
   *
   * <p>All DEPEND_ON conditions must be satisfied
   *
   * @param dependOnConditions list of DEPEND_ON conditions to evaluate
   * @param workflowRun the running workflow (provides the run ID to scope the check)
   * @return {@code true} if all dependencies are satisfied
   */
  private boolean evaluateDependOnConditions(
      List<Condition> dependOnConditions, Workflow workflowRun) {
    for (Condition condition : dependOnConditions) {
      String dependentStepTemplateId = condition.getValue();
      if (dependentStepTemplateId == null || dependentStepTemplateId.isBlank()) {
        log.error(
            "[Chaining] DEPEND_ON condition has no step template ID value: {}", condition.getId());
        return false;
      }

      boolean executed =
          stepRepository.existsByStepTemplateIdAndWorkflowId(
              dependentStepTemplateId, workflowRun.getId());

      if (!executed) {
        log.debug(
            "[Chaining] DEPEND_ON not satisfied: step template {} has not been executed in workflow run {}",
            dependentStepTemplateId,
            workflowRun.getId());
        return false;
      }

      if (stepRepository.existsUnfinishedByStepTemplateIdAndWorkflowRunId(
          dependentStepTemplateId, workflowRun.getId())) {
        log.debug(
            "[Chaining] DEPEND_ON not satisfied: step template {} has not ended in workflow run {}",
            dependentStepTemplateId,
            workflowRun.getId());
        return false;
      }
    }
    return true;
  }

  /**
   * Evaluates all filter conditions for a step against the local and global state pools.
   *
   * <p>For each root filter condition tree, values are resolved at the leaf level (where each leaf
   * has its own keyType), not at the root level. This correctly handles AND/OR trees where the root
   * has no keyType, but children do.
   *
   * <p>Values are resolved in this order per leaf:
   *
   * <ol>
   *   <li>From the workflow local state pool (step-specific accumulated values from propagation)
   *   <li>From the workflow global state pool (values produced by other actions)
   * </ol>
   *
   * <p>All root filter conditions must be satisfied (AND semantics at the top level).
   *
   * @param filterConditions list of root filter conditions to evaluate
   * @param workflowRun the running workflow for accessing the state pools
   * @param stepTemplate the step template for accessing local state
   * @param markingOut receives, once every filter is satisfied, the marking the step takes from
   *     them (see {@link #lowestFilterMarkings})
   * @return {@code true} if all filter conditions are satisfied
   */
  private boolean evaluateFilterConditions(
      List<Condition> filterConditions,
      Workflow workflowRun,
      Step stepTemplate,
      List<MarkingPaths> markingOut) {

    Supplier<WorkflowContext> contextSupplier =
        new Supplier<>() {
          private WorkflowContext cached;

          @Override
          public WorkflowContext get() {
            if (cached == null) {
              cached = fetchFilterContext(workflowRun, stepTemplate, filterConditions);
            }
            return cached;
          }
        };

    for (Condition filterCondition : filterConditions) {
      if (!isFilterTreeSatisfied(filterCondition, contextSupplier, ADMIT_ALL)) {
        log.info(
            "[Chaining] Filter tree NOT satisfied: rootId={}, rootType={}, rootKeyTypes={}, childrenCount={}",
            filterCondition.getId(),
            filterCondition.getType(),
            filterCondition.getKeyTypes(),
            filterCondition.getConditionChildren() != null
                ? filterCondition.getConditionChildren().size()
                : 0);
        return false;
      }
    }

    if (markingsOn()) {
      markingOut.add(lowestFilterMarkings(filterConditions, contextSupplier, workflowRun));
    }
    return true;
  }

  /**
   * The marking a step takes from the filters that opened it: every lowest level whose values
   * satisfy every filter on their own, each one a path (ADR-027). A step that a GREEN value opens
   * is visible to a GREEN reader even when RED values match too; a step that only a RED value opens
   * keeps RED, or a RED scan could gate a GREEN step with no trace left on it. When no single level
   * is enough (the filters need values of unrelated markings together), every value read counts.
   */
  private MarkingPaths lowestFilterMarkings(
      List<Condition> filterConditions,
      Supplier<WorkflowContext> contextSupplier,
      Workflow workflowRun) {
    WorkflowContext context = contextSupplier.get();
    List<WorkflowStateEntries> pools =
        Stream.of(context.localEntries(), context.globalEntries())
            .filter(Objects::nonNull)
            .toList();
    List<String> allMarkings =
        ChainingMarkings.union(pools.stream().map(WorkflowStateEntries::allMarkings).toList());
    if (allMarkings.isEmpty()) {
      return MarkingPaths.UNMARKED;
    }

    Map<String, MarkingDefinition> definitions =
        markingDefinitionService.findAllByIds(allMarkings, workflowRun.getTenant().getId()).stream()
            .collect(Collectors.toMap(MarkingDefinition::getId, definition -> definition));
    Set<Set<String>> levels = new HashSet<>();
    levels.add(Set.of());
    pools.forEach(pool -> levels.addAll(pool.markingSets()));

    List<Set<String>> satisfyingLevels =
        levels.stream()
            .filter(
                level ->
                    filterConditions.stream()
                        .allMatch(
                            condition ->
                                isFilterTreeSatisfied(
                                    condition,
                                    contextSupplier,
                                    marking ->
                                        ChainingMarkings.covers(definitions, level, marking))))
            .toList();
    return satisfyingLevels.isEmpty()
        ? MarkingPaths.single(allMarkings)
        : ChainingMarkings.reduce(definitions, MarkingPaths.of(satisfyingLevels));
  }

  /**
   * Recursively evaluates a filter condition tree, resolving values at the leaf level.
   *
   * <p>For AND/OR nodes, recurses into children. For leaf nodes (EQ, NEQ, etc.), resolves the
   * actual value using the leaf's own keyType from the local and global state pools and compares it
   * against the leaf's target value.
   *
   * @param condition the condition node to evaluate (may be AND/OR or a leaf)
   * @param contextSupplier lazy supplier for the workflow context (loaded on first leaf access)
   * @param admitsMarking the values a leaf may read, by their marking; {@link #ADMIT_ALL} reads
   *     every value and is the only evaluation that logs an unsatisfied leaf
   * @return {@code true} if the condition tree is satisfied
   */
  private boolean isFilterTreeSatisfied(
      Condition condition,
      Supplier<WorkflowContext> contextSupplier,
      Predicate<MarkingPaths> admitsMarking) {

    if (condition == null) {
      return true;
    }

    // AND node: all children must be satisfied
    if (condition.getType() == ConditionType.AND) {
      if (condition.getConditionChildren() == null || condition.getConditionChildren().isEmpty()) {
        // A childless AND cannot be produced by any creation path: an action with no condition
        // creates no Condition at all, and an AND group is always created with >=1 child. This case
        // means an abnormal/corrupted condition tree.
        // The fail-safe is to keep the gate closed, and so, we return false here.
        // Consistent with the empty-OR case, which also returns false.
        return false;
      }
      return condition.getConditionChildren().stream()
          .allMatch(child -> isFilterTreeSatisfied(child, contextSupplier, admitsMarking));
    }

    // OR node: at least one child must be satisfied
    if (condition.getType() == ConditionType.OR) {
      if (condition.getConditionChildren() == null || condition.getConditionChildren().isEmpty()) {
        return false;
      }
      return condition.getConditionChildren().stream()
          .anyMatch(child -> isFilterTreeSatisfied(child, contextSupplier, admitsMarking));
    }

    // Leaf node: load context, resolve values, then evaluate.
    // A leaf is satisfied if ANY value from the resolved pool matches the condition.
    WorkflowContext context = contextSupplier.get();
    List<String> valuesToCheck =
        resolveAllFilterValues(
            condition, context.globalEntries(), context.localEntries(), admitsMarking);

    boolean result =
        valuesToCheck.stream()
            .anyMatch(val -> conditionUtils.evaluateLeafCondition(val, condition));
    if (!result && admitsMarking == ADMIT_ALL) {
      log.info(
          "[Chaining] Filter leaf NOT satisfied: type={}, keyTypes={}, conditionValue={}, resolvedValues={}",
          condition.getType(),
          condition.getKeyTypes(),
          condition.getValue(),
          valuesToCheck);
    }
    return result;
  }

  /**
   * Resolves all candidate values for a filter condition by looking at: - The local state
   * (step-specific accumulated values from propagation) - The global state (finding pool from other
   * actions)
   *
   * <p>This method returns ALL available values so that the caller can check if ANY of them
   * satisfies the condition. This is necessary when multiple values are stored under the same key
   * type.
   *
   * @param condition the filter condition whose keyType identifies the field
   * @param globalEntries global workflow state entries (may be null if not yet loaded)
   * @param localEntries local workflow state entries (may be null if not yet loaded)
   * @param admitsMarking the values to keep, by their marking in the pool they come from
   * @return list of all candidate values (may be empty, never null)
   */
  private List<String> resolveAllFilterValues(
      Condition condition,
      WorkflowStateEntries globalEntries,
      WorkflowStateEntries localEntries,
      Predicate<MarkingPaths> admitsMarking) {

    List<String> candidates = new ArrayList<>();
    for (String key : resolveConditionKeyNames(condition)) {
      // 1. Try local state pool (step-specific accumulated values from propagation)
      candidates.addAll(getAllValuesFromEntries(localEntries, key, admitsMarking));

      // 2. Try global state pool (finding pool from other actions)
      candidates.addAll(getAllValuesFromEntries(globalEntries, key, admitsMarking));
    }

    return candidates;
  }

  /**
   * Returns the values for a given key from workflow state entries whose marking is admitted.
   *
   * @param entries workflow state entries (may be null)
   * @param key the key to look up
   * @param admitsMarking the values to keep, by their marking in {@code entries}
   * @return set of values (empty if not found, never null)
   */
  private Set<String> getAllValuesFromEntries(
      WorkflowStateEntries entries, String key, Predicate<MarkingPaths> admitsMarking) {
    if (entries == null || key == null) {
      return Set.of();
    }
    WorkflowStateEntries.Input input = entries.getInputByKey(key);
    if (input == null || input.getValues() == null || input.getValues().isEmpty()) {
      return Set.of();
    }
    if (admitsMarking == ADMIT_ALL) {
      return input.getValues();
    }
    return input.getValues().stream()
        .filter(value -> admitsMarking.test(entries.markingOf(key, value)))
        .collect(Collectors.toSet());
  }

  /**
   * Returns {@code true} if the given step has at least one condition of type {@link
   * ConditionType#MAPPER}.
   *
   * @param step the step to inspect
   * @return {@code true} if a mapper condition is linked to the step, {@code false} otherwise
   */
  public boolean hasConditionMapper(Step step) {
    return step.getConditions().stream().anyMatch(conditionUtils::isMapperCondition);
  }

  /**
   * Links existing condition roots to a step via the conditions_steps join table. A condition of
   * another tenant than the step's is an unknown id.
   *
   * @param step the step to link
   * @param conditionRootIds IDs of existing root conditions to link; ignored if null or empty
   */
  public void linkExistingConditionsToStep(Step step, List<String> conditionRootIds) {
    if (conditionRootIds == null || conditionRootIds.isEmpty()) {
      return;
    }
    String tenantId = step.getTenant().getId();
    for (String conditionRootId : conditionRootIds) {
      Condition root = findConditionRootById(conditionRootId, tenantId);
      linkToStep(root, step, true);
      conditionRepository.save(root);
    }
  }

  // -- PRIVATE HELPERS --

  /**
   * Links a list of steps to a root condition via the conditions_steps join table.
   *
   * <p>Each step is linked with is_root=true since only the root condition carries the step
   * association at tree level.
   *
   * @param root the root condition to link
   * @param stepIds list of step IDs to link; ignored if null or empty
   */
  private void linkStepsToRoot(Condition root, List<String> stepIds) {
    if (stepIds == null || stepIds.isEmpty()) {
      return;
    }

    // Remove duplicates while preserving order
    List<String> uniqueStepIds = new ArrayList<>(new LinkedHashSet<>(stepIds));

    // A step of another tenant than the condition's is an unknown id.
    List<Step> steps = stepRepository.findAllByIdInTenant(uniqueStepIds, root.getTenant().getId());

    if (steps.size() != uniqueStepIds.size()) {
      Set<String> found = steps.stream().map(Step::getId).collect(Collectors.toSet());

      List<String> missing = uniqueStepIds.stream().filter(id -> !found.contains(id)).toList();

      throw new EntityNotFoundException("Steps not found: " + missing);
    }

    steps.forEach(step -> linkToStep(root, step, true));

    conditionRepository.save(root);
  }

  private void validateConditionInputKeyTypes(List<ConditionCreateInput> conditionInputs) {
    for (ConditionCreateInput conditionInput : conditionInputs) {
      List<PrimitiveType> rawKeyTypes =
          ConditionKeyTypesUtils.normalize(conditionInput.getKeyTypes());
      if (conditionInput.getType() != ConditionType.MAPPER && rawKeyTypes.size() > 1) {
        throw new BadRequestException(
            "Only mapper conditions can define multiple condition_key_types");
      }
      assertConditionInputValueFormat(conditionInput);
    }
  }

  /**
   * Rejects a condition whose value cannot match the format of the type it compares.
   *
   * <p>The editor performs the same check from the primitive type descriptors, but a direct API
   * call bypasses it entirely. Without this guard a malformed operand is persisted silently and
   * then simply never matches at evaluation time, which surfaces as a workflow that does not
   * trigger rather than as an error.
   *
   * <p>The decision is delegated to {@link PrimitiveFormatValidator}, which is operator aware:
   * grouping nodes (AND / OR), mappers, dependencies and unary operators carry no comparable value,
   * and IN / NIN are evaluated as substring matches so a partial operand stays legitimate.
   *
   * @throws BadRequestException if the value does not satisfy the format of its key type
   */
  private void assertConditionInputValueFormat(ConditionCreateInput conditionInput) {
    // Resolved exactly as persistence does rather than read raw: an empty key type list is stored
    // as Text, so validating the raw list would either skip the check or target the wrong type.
    List<PrimitiveType> keyTypes =
        ConditionKeyTypesUtils.normalizeForConditionType(
            conditionInput.getKeyTypes(),
            conditionInput.getType(),
            conditionInput.getMappingType());
    if (keyTypes == null || keyTypes.isEmpty()) {
      return;
    }
    PrimitiveType keyType = keyTypes.getFirst();
    if (PrimitiveFormatValidator.isAccepted(
        keyType, conditionInput.getType(), conditionInput.getValue())) {
      return;
    }
    throw new BadRequestException(
        "The condition on '"
            + conditionInput.getKey()
            + "' compares a '"
            + keyType.label
            + "' value, but '"
            + conditionInput.getValue()
            + "' does not match the expected format for that type.");
  }

  /**
   * Identifies the root condition input, the one with no parent reference.
   *
   * <p>For non-MAPPER conditions, exactly one root is expected. For MAPPER conditions, multiple
   * roots are allowed (each mapper is independent).
   *
   * @param inputs flat list of condition inputs
   * @return the root {@link ConditionCreateInput}
   * @throws IllegalArgumentException if zero or more than one non-MAPPER root is found
   */
  public ConditionCreateInput findRootConditionInput(List<ConditionCreateInput> inputs) {
    List<ConditionCreateInput> roots = findRootConditionInputs(inputs);
    if (roots.size() != 1) {
      throw new IllegalArgumentException(
          "New step (TEMPLATE): Only 1 condition can be first parent");
    }
    return roots.getFirst();
  }

  /**
   * Identifies all root condition inputs, those with no parent reference.
   *
   * <p>For MAPPER conditions, multiple roots are allowed since each mapper is an independent
   * mapping. For other condition types, the caller should validate that exactly one root exists.
   *
   * @param inputs flat list of condition inputs
   * @return list of root {@link ConditionCreateInput}s
   * @throws IllegalArgumentException if no root is found
   */
  public List<ConditionCreateInput> findRootConditionInputs(List<ConditionCreateInput> inputs) {
    List<ConditionCreateInput> roots =
        inputs.stream().filter(c -> c.getTemporaryIdConditionParent() == null).toList();
    if (roots.isEmpty()) {
      throw new IllegalArgumentException(
          "New step (TEMPLATE): At least 1 condition must be a root (no parent)");
    }
    return roots;
  }

  /**
   * Links a condition to a step via the join table, or updates the root flag if already linked.
   *
   * @param condition the condition to link
   * @param step the target step (must have an ID)
   * @param isRoot true if this is the root condition for the step
   */
  public void linkToStep(Condition condition, Step step, boolean isRoot) {
    if (condition == null || step == null || step.getId() == null) {
      throw new BadRequestException("Steps must have a valid condition or step id");
    }

    List<ConditionStep> conditionSteps = condition.getConditionSteps();
    if (conditionSteps == null) {
      conditionSteps = new ArrayList<>();
      condition.setConditionSteps(conditionSteps);
    }

    ConditionStep existingLink =
        conditionSteps.stream()
            .filter(link -> link.getStep() != null)
            .filter(link -> Objects.equals(link.getStep().getId(), step.getId()))
            .findFirst()
            .orElse(null);

    if (existingLink != null) {
      // A link between this condition and step already exists.
      // We update the root flag instead of creating a duplicate link.
      existingLink.setRoot(isRoot);
      return;
    }

    ConditionStep link = new ConditionStep();
    link.setCondition(condition);
    link.setStep(step);
    link.setRoot(isRoot);
    conditionSteps.add(link);
  }

  /**
   * Removes the link between a condition and a step, from both the condition and the step
   * collections.
   *
   * <p>Both collections own the link with orphan removal: a link left on one side while removed
   * from the other is deleted at the next flush and then reached again by a cascade from the side
   * still holding it, which fails the save with {@code ObjectDeletedException}.
   *
   * @param condition the condition to unlink
   * @param stepId the step ID to remove from the condition's step list
   */
  public void unlinkFromStep(Condition condition, String stepId) {
    if (condition == null || stepId == null || stepId.isBlank()) {
      return;
    }

    List<ConditionStep> conditionSteps = condition.getConditionSteps();
    if (conditionSteps == null || conditionSteps.isEmpty()) {
      return;
    }

    conditionSteps.removeIf(
        link -> {
          Step step = link.getStep();
          if (step == null || !Objects.equals(step.getId(), stepId)) {
            return false;
          }
          if (step.getConditionSteps() != null) {
            step.getConditionSteps().removeIf(stepLink -> stepLink == link);
          }
          return true;
        });
  }

  /**
   * Builds execution batches for a template step from workflow global/local mapper states.
   *
   * <p>For each mapper on the template, this method collects candidate values from the relevant
   * partition (GLOBAL or LOCAL), computes the Cartesian product of all dynamic values, merges
   * DEFAULT mapper values, and keeps only combinations that satisfy required execution keys. Unique
   * combinations are tracked via hash to avoid duplicate executions and returned as ready-to-run
   * input batches with resolved mapper conditions. Hashes are only prepared in memory here and are
   * committed later by the caller through .
   *
   * @param stepTemplate step template for which input combinations are generated
   * @param workflowRun active workflow run used to resolve global/local workflow states
   * @return list of execution batches; empty when no mapper-driven execution is currently possible
   */
  public List<ConditionService.ExecutionBatch> prepareInputsForStepExecution(
      Step stepTemplate, Workflow workflowRun, List<Condition> mappers) {

    // No mappers means a default execution batch
    if (mappers.isEmpty()) {
      return List.of(new ConditionService.ExecutionBatch(null, List.of(), null));
    }

    // Load only the state entries the dynamic mappers can read (ADR-011)
    WorkflowContext context = fetchMapperContext(workflowRun, stepTemplate, mappers);

    // Prepare Inputs
    MapperInputPreparation preparation =
        prepareMapperInputs(mappers, context.localEntries(), context.globalEntries());

    // Invalid dynamic mapper definitions cannot produce executable combinations.
    if (preparation.hasMissingDynamicValues()) {
      return Collections.emptyList();
    }

    // Build execution batches used as inputs for step execution.
    // Hashes are not committed here. The caller commits only hashes of batches
    // that actually proceed (i.e. are not rate-limited) via commitHashes().
    List<ExecutionBatch> batches =
        buildExecutionBatches(
            mappers, context.localEntries(), context.globalEntries(), preparation, markingsOn());

    return batches;
  }

  /**
   * Loads the state views a filter evaluation reads: the input values of the keys of its leaves, in
   * the local and global states. Filters never read correlated tuples nor execution hashes.
   */
  private WorkflowContext fetchFilterContext(
      Workflow workflowRun, Step stepTemplate, List<Condition> filterConditions) {
    Set<String> keys = collectFilterKeyNames(filterConditions);
    return new WorkflowContext(
        workflowStateService.loadLocalEntries(stepTemplate, workflowRun, keys, false, false),
        workflowStateService.loadGlobalEntries(workflowRun, keys, false));
  }

  /**
   * Loads the state views a mapper evaluation reads: input values and correlated tuples of the
   * dynamic mappers' source keys, from the pool(s) they actually read, plus the step's committed
   * execution hashes (always local).
   *
   * <p>Pool rules mirror {@link #resolveMapperPairs} and {@link #buildExecutionBatches}: a GLOBAL
   * mapper reads the global pool, any other dynamic mapper the local one, and the correlated-first
   * step (two dynamic mappers or more) reads the global pool when no mapper is LOCAL.
   */
  private WorkflowContext fetchMapperContext(
      Workflow workflowRun, Step stepTemplate, List<Condition> mappers) {
    Set<String> keys = collectMapperSourceKeys(mappers);
    List<MappingType> dynamicTypes =
        mappers.stream()
            .map(Condition::getMappingType)
            .filter(type -> type != MappingType.DEFAULT)
            .toList();
    boolean readsLocal = dynamicTypes.stream().anyMatch(type -> type != MappingType.GLOBAL);
    boolean readsGlobal =
        dynamicTypes.contains(MappingType.GLOBAL)
            || (dynamicTypes.size() >= 2 && !dynamicTypes.contains(MappingType.LOCAL));

    WorkflowStateEntries localEntries =
        workflowStateService.loadLocalEntries(
            stepTemplate, workflowRun, readsLocal ? keys : Set.of(), true, true);
    WorkflowStateEntries globalEntries =
        readsGlobal
            ? workflowStateService.loadGlobalEntries(workflowRun, keys, true)
            : WorkflowStateEntries.empty();
    return new WorkflowContext(localEntries, globalEntries);
  }

  /** Key names read by the leaves of the given filter trees. */
  private Set<String> collectFilterKeyNames(List<Condition> filterConditions) {
    Set<String> keys = new HashSet<>();
    Deque<Condition> toVisit = new ArrayDeque<>(filterConditions);
    while (!toVisit.isEmpty()) {
      Condition condition = toVisit.pop();
      keys.addAll(resolveConditionKeyNames(condition));
      if (condition.getConditionChildren() != null) {
        toVisit.addAll(condition.getConditionChildren());
      }
    }
    return keys;
  }

  /** Source key names read by the dynamic (non-DEFAULT) mappers. */
  private Set<String> collectMapperSourceKeys(List<Condition> mappers) {
    return mappers.stream()
        .filter(mapper -> mapper.getMappingType() != MappingType.DEFAULT)
        .flatMap(mapper -> resolveMapperSourceKeys(mapper).stream())
        .collect(Collectors.toSet());
  }

  /**
   * Returns the set of execution hashes already committed in the local workflow state for the given
   * step template. These are the input combinations (or per-target combinations) that have already
   * been turned into READY steps and must not be executed again.
   *
   * @param stepTemplate the step template whose local state stores the hash set
   * @param workflowRun the running workflow
   * @return the committed hash set, or an empty set if no local state exists yet
   */
  public Set<String> getCommittedHashes(Step stepTemplate, Workflow workflowRun) {
    return workflowStateService.getCommittedHashes(stepTemplate, workflowRun);
  }

  /**
   * Commits the given execution hashes into the local workflow state for the step template,
   * preventing those input combinations from being re-executed in the future.
   *
   * <p>Only hashes of batches that are about to be turned into READY steps should be committed.
   * Batches that were delayed (e.g. due to rate limiting) must <b>not</b> have their hash committed
   * so that they can be retried later.
   *
   * @param stepTemplate the step template whose local state stores the hash set
   * @param workflowRun the running workflow
   * @param hashes the set of hashes to commit
   * @return the hashes actually committed by this call; a hash missing from the result was already
   *     committed (possibly by a concurrent evaluation) and its batch must not be executed
   */
  public Set<String> commitHashes(Step stepTemplate, Workflow workflowRun, Set<String> hashes) {
    return workflowStateService.commitHashes(stepTemplate, workflowRun, hashes);
  }

  /**
   * Prepares mapper inputs.
   *
   * <p>DEFAULT values are stored as static values. Dynamic mapper values are collected from their
   * source pool when available. Missing dynamic values are allowed because correlated data may
   * still produce valid batches.
   */
  private MapperInputPreparation prepareMapperInputs(
      List<Condition> mappers,
      WorkflowStateEntries localEntries,
      WorkflowStateEntries globalEntries) {
    List<List<WorkflowStateEntries.Pair>> allPairsList = new ArrayList<>();
    List<DynamicMapperContext> dynamicMappers = new ArrayList<>();
    Map<String, String> defaultValues = new HashMap<>();

    for (Condition mapper : mappers) {
      if (mapper.getMappingType() == MappingType.DEFAULT) {
        // DEFAULT: value is static, no state lookup needed.
        // Stored in defaultValues so it is included in every batch's inputString.
        // If blank, skip — the injector contract default for that field is preserved.
        String key = resolveMapperTargetKey(mapper);
        String value = mapper.getValue();
        if (key != null && !key.isBlank() && value != null && !value.isBlank()) {
          defaultValues.put(key, value);
        }
        continue;
      }

      List<String> sourceKeys = resolveMapperSourceKeys(mapper);
      if (sourceKeys.isEmpty()) {
        log.warn("[Chaining] Skipping mapper {} because keyTypes are missing", mapper.getId());
        return new MapperInputPreparation(List.of(), List.of(), Map.of(), true);
      }

      DynamicMapperContext mapperContext =
          new DynamicMapperContext(mapper, sourceKeys, mapper.getMappingType());
      List<WorkflowStateEntries.Pair> pairs =
          resolveMapperPairs(mapperContext, localEntries, globalEntries);
      if (!pairs.isEmpty()) {
        allPairsList.add(pairs);
      }
      dynamicMappers.add(mapperContext);
    }

    return new MapperInputPreparation(allPairsList, dynamicMappers, defaultValues, false);
  }

  /**
   * Builds execution batches in two steps.
   *
   * <p>Step 1 uses correlated tuples when there are at least 2 dynamic keys. Covered keys come from
   * the tuple. Missing keys are completed from LOCAL or GLOBAL pools based on MappingType.
   *
   * <p>Step 2 runs the fallback cartesian product after step 1. Dedup removes duplicate combos.
   *
   * <p>DEFAULT values are added at the end for every batch. Hashes are not committed here. The
   * caller commits them with {@code commitHashes()}.
   */
  private List<ConditionService.ExecutionBatch> buildExecutionBatches(
      List<Condition> mappers,
      WorkflowStateEntries localEntries,
      WorkflowStateEntries globalEntries,
      MapperInputPreparation preparation,
      boolean markingsOn) {

    List<ConditionService.ExecutionBatch> batches = new ArrayList<>();
    Map<String, Integer> pendingBatches = new HashMap<>();
    // Step 1: correlated-first (useful only with >= 2 dynamic mappers)
    if (preparation.dynamicMappers().size() >= 2) {
      WorkflowStateEntries correlatedPool =
          preparation.hasAnyLocal() ? localEntries : globalEntries;
      Set<String> candidateKeys =
          preparation.dynamicMappers().stream()
              .flatMap(mapper -> mapper.sourceKeys().stream())
              .collect(Collectors.toSet());
      List<WorkflowStateEntries.Correlated> candidates =
          correlatedPool.findCandidateCorrelated(candidateKeys);

      for (WorkflowStateEntries.Correlated tuple : candidates) {
        List<List<WorkflowStateEntries.Pair>> perMapperPairs = new ArrayList<>();
        List<MarkingSource> markingSources = new ArrayList<>();
        boolean skipTuple = false;

        for (DynamicMapperContext mapperContext : preparation.dynamicMappers()) {
          List<WorkflowStateEntries.Pair> coveredPairs =
              tuple.getValues().stream()
                  .filter(pair -> mapperContext.sourceKeys().contains(pair.key()))
                  .toList();
          if (!coveredPairs.isEmpty()) {
            perMapperPairs.add(coveredPairs);
            // A value taken from the tuple holds the marking of the tuple's producer.
            markingSources.add(pair -> tuple.getMarking());
            continue;
          }

          List<WorkflowStateEntries.Pair> fallbackPairs =
              resolveMapperPairs(mapperContext, localEntries, globalEntries);
          if (fallbackPairs.isEmpty()) {
            skipTuple = true;
            break;
          }
          perMapperPairs.add(fallbackPairs);
          markingSources.add(poolMarkingSource(mapperContext, localEntries, globalEntries));
        }

        if (skipTuple) {
          continue;
        }

        for (List<WorkflowStateEntries.Pair> comboPairs :
            localEntries.cartesianProduct(perMapperPairs)) {
          tryAddBatch(
              comboPairs,
              preparation,
              markingsOn ? markingSources : null,
              localEntries,
              mappers,
              pendingBatches,
              batches);
        }
      }
    }

    // Step 2: fallback cartesian (always runs; dedup skips duplicates from step 1)
    List<MarkingSource> poolSources =
        markingsOn
            ? preparation.dynamicMappers().stream()
                .map(mapper -> poolMarkingSource(mapper, localEntries, globalEntries))
                .toList()
            : null;
    for (List<WorkflowStateEntries.Pair> comboPairs :
        localEntries.cartesianProduct(preparation.dynamicPairs())) {
      tryAddBatch(
          comboPairs, preparation, poolSources, localEntries, mappers, pendingBatches, batches);
    }

    return batches;
  }

  /**
   * Builds the combo map exposed as the batch's {@code inputString}, keyed by source type name.
   *
   * <p>This is purely a display/lookup structure (e.g. for filter conditions reading a value by
   * type). It intentionally may collapse several dynamic mappers sharing the same source type into
   * one entry; hashing and per-mapper value resolution never rely on it (see {@link #comboIdentity}
   * and {@link #resolveMapperRuntimeValue}), so that collapsing can no longer cause combinations to
   * be dropped or duplicated.
   */
  private Map<String, String> toComboMap(List<WorkflowStateEntries.Pair> pairs) {
    Map<String, String> combo = new TreeMap<>();
    pairs.stream()
        .filter(pair -> pair.value() != null)
        .forEach(pair -> combo.put(pair.key(), pair.value()));
    return combo;
  }

  /**
   * Builds a map keyed by each dynamic mapper's position, holding the value picked for it in this
   * combination.
   *
   * <p>{@code comboPairs} has exactly one entry per mapper in {@code dynamicMappers}, in the same
   * order (see {@link #buildExecutionBatches}). Keying by position instead of by source type name
   * keeps every mapper's chosen value distinct, even when two mappers share the same source type.
   * Previously, collapsing by type name silently merged "swapped" combinations (e.g.
   * mapper1=A/mapper2=B vs mapper1=B/mapper2=A) into the same hash, which caused some valid
   * combinations to be dropped and others to be re-attempted as duplicates.
   */
  private Map<String, String> comboIdentity(List<WorkflowStateEntries.Pair> comboPairs) {
    Map<String, String> identity = new TreeMap<>();
    for (int i = 0; i < comboPairs.size(); i++) {
      identity.put("mapper#" + i, comboPairs.get(i).value());
    }
    return identity;
  }

  private List<WorkflowStateEntries.Pair> resolveMapperPairs(
      DynamicMapperContext mapperContext,
      WorkflowStateEntries localEntries,
      WorkflowStateEntries globalEntries) {
    List<WorkflowStateEntries.Pair> pairs = new ArrayList<>();
    Set<String> seenValues = new HashSet<>();
    for (String sourceKey : mapperContext.sourceKeys()) {
      Set<String> values = new LinkedHashSet<>();
      Set<String> directValues =
          resolveValuesByMappingType(
              sourceKey, mapperContext.mappingType(), localEntries, globalEntries);
      if (directValues != null) {
        values.addAll(directValues);
      }
      values.addAll(
          resolveCorrelatedValuesByMappingType(
              sourceKey, mapperContext.mappingType(), localEntries, globalEntries));
      if (values == null || values.isEmpty()) {
        continue;
      }
      for (String value : values) {
        if (seenValues.add(value)) {
          pairs.add(new WorkflowStateEntries.Pair(sourceKey, value));
        }
      }
    }

    // A defined value can be set on a mapper independently of any linked primitive type(s), and
    // must keep being used as one more candidate even after type(s) are linked — it should never
    // be silently discarded just because the mapper is no longer MappingType.DEFAULT. Skip it if
    // it's already present in the pool (would otherwise generate two combinations with the exact
    // same effective value for this mapper).
    String definedValue = mapperContext.mapper().getValue();
    if (definedValue != null && !definedValue.isBlank() && seenValues.add(definedValue)) {
      String targetKey = resolveMapperTargetKey(mapperContext.mapper());
      pairs.add(
          new WorkflowStateEntries.Pair(
              targetKey != null ? targetKey : "DEFINED_VALUE", definedValue));
    }

    if (pairs.isEmpty()) {
      String sourceKey =
          mapperContext.sourceKeys().isEmpty()
              ? OPTIONAL_MISSING_SOURCE_KEY
              : mapperContext.sourceKeys().getFirst();
      pairs.add(new WorkflowStateEntries.Pair(sourceKey, null));
    }

    return pairs;
  }

  private Set<String> resolveCorrelatedValuesByMappingType(
      String key,
      MappingType mappingType,
      WorkflowStateEntries localEntries,
      WorkflowStateEntries globalEntries) {
    WorkflowStateEntries sourceEntries =
        mappingType == MappingType.GLOBAL ? globalEntries : localEntries;
    if (sourceEntries.getCorrelated() == null || sourceEntries.getCorrelated().isEmpty()) {
      return Set.of();
    }
    return sourceEntries.getCorrelated().stream()
        .flatMap(tuple -> tuple.getValues().stream())
        .filter(pair -> key.equals(pair.key()))
        .map(WorkflowStateEntries.Pair::value)
        .filter(Objects::nonNull)
        .filter(value -> !value.isBlank())
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  /**
   * Resolves input values for a key from the correct state pool based on mapping type.
   *
   * <p>GLOBAL values come from workflow global state. LOCAL and other dynamic types are read from
   * the step local state.
   */
  private Set<String> resolveValuesByMappingType(
      String key,
      MappingType mappingType,
      WorkflowStateEntries localEntries,
      WorkflowStateEntries globalEntries) {
    return mappingType == MappingType.GLOBAL
        ? globalEntries.getInputByKey(key).getValues()
        : localEntries.getInputByKey(key).getValues();
  }

  /**
   * Adds one batch if valid and not duplicated.
   *
   * <p>Skips combos that miss required keys or are already known by hash. Static DEFAULT values are
   * merged after dedup. While markings are tracked, a combination already executed is kept: the
   * caller drops it before readying anything, after comparing its marking with the executed step's
   * (a less restricted producer may have found its values since). A combination found again in the
   * same evaluation, from another tuple or from the pools, adds its marking as one more path to the
   * pending batch.
   *
   * @param markingSources the marking of the value each dynamic mapper took, by mapper position;
   *     {@code null} when markings are not tracked
   */
  private void tryAddBatch(
      List<WorkflowStateEntries.Pair> comboPairs,
      MapperInputPreparation preparation,
      List<MarkingSource> markingSources,
      WorkflowStateEntries localEntries,
      List<Condition> mappers,
      Map<String, Integer> pendingBatches,
      List<ExecutionBatch> batches) {

    if (!coversAllDynamicMappers(comboPairs, preparation.dynamicMappers())) {
      return;
    }

    // The step holds the marking of every entry it consumes, read where the mapper took it: it only
    // exists through that data.
    MarkingPaths consumedMarkings =
        markingSources == null
            ? MarkingPaths.UNMARKED
            : IntStream.range(0, comboPairs.size())
                .filter(index -> comboPairs.get(index).value() != null)
                .mapToObj(index -> markingSources.get(index).of(comboPairs.get(index)))
                .reduce(MarkingPaths.UNMARKED, MarkingPaths::and);

    // The marking stays out of the hash: a combination already executed never runs again, even when
    // a less restricted producer later finds the same value.
    String hash = ChainingHashUtils.hashCombo(comboIdentity(comboPairs));
    Integer pending = pendingBatches.get(hash);
    if (pending != null) {
      // Another producer found the same combination: its marking is one more way to see the step.
      if (markingSources != null) {
        ExecutionBatch batch = batches.get(pending);
        MarkingPaths marking = ChainingMarkings.fromJson(batch.inputString()).or(consumedMarkings);
        batches.set(
            pending,
            new ExecutionBatch(
                ChainingMarkings.replaceInJson(batch.inputString(), marking),
                batch.usedMappers(),
                hash));
      }
      return;
    }
    if (markingSources == null && localEntries.getHashExecution().contains(hash)) {
      return;
    }

    Map<String, String> fullInput = new HashMap<>(toComboMap(comboPairs));
    fullInput.putAll(preparation.defaultValues());

    List<Condition> resolvedMappers =
        mappers.stream()
            .map(template -> toResolvedMapper(template, preparation.dynamicMappers(), comboPairs))
            .collect(Collectors.toList());

    batches.add(
        new ConditionService.ExecutionBatch(
            ChainingMarkings.addToJson(gson.toJson(fullInput), consumedMarkings),
            resolvedMappers,
            hash));
    pendingBatches.put(hash, batches.size() - 1);
  }

  /**
   * A combo built from a mapper cartesian product always has exactly one pair per dynamic mapper,
   * in the same order as {@code dynamicMappers}. If a dynamic mapper had no candidate value at all,
   * it is missing from {@code comboPairs} entirely (see {@link #buildExecutionBatches}), so a plain
   * size comparison is enough to detect incomplete combos.
   */
  private boolean coversAllDynamicMappers(
      List<WorkflowStateEntries.Pair> comboPairs, List<DynamicMapperContext> dynamicMappers) {
    return comboPairs.size() == dynamicMappers.size();
  }

  /** Creates a resolved copy of a mapper condition with its value filled from the combo. */
  private Condition toResolvedMapper(
      Condition template,
      List<DynamicMapperContext> dynamicMappers,
      List<WorkflowStateEntries.Pair> comboPairs) {
    Condition resolved = new Condition();
    resolved.setType(ConditionType.MAPPER);
    resolved.setKey(resolveMapperTargetKey(template));
    resolved.setKeyTypes(template.getKeyTypes());
    resolved.setMappingType(template.getMappingType());
    resolved.setDescription(template.getDescription());
    resolved.setName(template.getName());
    resolved.setWorkflowId(template.getWorkflowId());
    resolved.setCreationDate(Instant.now());
    resolved.setUpdateDate(Instant.now());
    String value = resolveMapperRuntimeValue(template, dynamicMappers, comboPairs);
    if (value != null) {
      resolved.setValue(value);
    } else if (template.getMappingType() == MappingType.DEFAULT) {
      // DEFAULT mapper with no keyTypes: value is already known statically.
      resolved.setValue(template.getValue());
    }
    return resolved;
  }

  /**
   * Resolves the value picked for one specific dynamic mapper in this combo.
   *
   * <p>Looks up {@code template}'s own position in {@code dynamicMappers} (by reference, since
   * dynamic mappers are the very same {@link Condition} instances passed to {@link
   * #prepareInputsForStepExecution}) and returns the matching entry in {@code comboPairs}. This
   * guarantees each mapper reads back exactly the value chosen for it, even when another mapper
   * shares the same source type.
   */
  private String resolveMapperRuntimeValue(
      Condition template,
      List<DynamicMapperContext> dynamicMappers,
      List<WorkflowStateEntries.Pair> comboPairs) {
    for (int i = 0; i < dynamicMappers.size() && i < comboPairs.size(); i++) {
      if (dynamicMappers.get(i).mapper() == template) {
        return comboPairs.get(i).value();
      }
    }
    return null;
  }

  private String resolveMapperTargetKey(Condition mapper) {
    if (mapper.getKey() != null && !mapper.getKey().isBlank()) {
      return mapper.getKey();
    }
    List<String> sourceKeys = resolveMapperSourceKeys(mapper);
    return sourceKeys.isEmpty() ? null : sourceKeys.getFirst();
  }

  private List<String> resolveMapperSourceKeys(Condition mapper) {
    if (mapper.getKeyTypes() != null && !mapper.getKeyTypes().isEmpty()) {
      return mapper.getKeyTypes().stream()
          .filter(Objects::nonNull)
          .map(PrimitiveType::name)
          .distinct()
          .toList();
    }
    return List.of();
  }

  private List<PrimitiveType> resolveInputKeyTypes(ConditionCreateInput input) {
    return ConditionKeyTypesUtils.normalizeForConditionType(
        input.getKeyTypes(), input.getType(), input.getMappingType());
  }

  private List<String> resolveConditionKeyNames(Condition condition) {
    if (condition.getKeyTypes() != null && !condition.getKeyTypes().isEmpty()) {
      return condition.getKeyTypes().stream()
          .filter(Objects::nonNull)
          .map(PrimitiveType::name)
          .toList();
    }
    if (condition.getKey() != null) {
      return List.of(condition.getKey());
    }
    return List.of();
  }

  /**
   * Input payload and mapper conditions for one executable data-chaining batch.
   *
   * @param inputString resolved JSON input used to create a READY step
   * @param usedMappers mapper conditions used to build this input
   * @param hash deduplication hash for this input combination (nullable for non-mapper batches)
   */
  public record ExecutionBatch(String inputString, List<Condition> usedMappers, String hash) {}

  private record MapperInputPreparation(
      List<List<WorkflowStateEntries.Pair>> dynamicPairs,
      List<DynamicMapperContext> dynamicMappers,
      Map<String, String> defaultValues,
      boolean hasMissingDynamicValues) {

    /** True when at least one dynamic mapper is LOCAL. */
    boolean hasAnyLocal() {
      return dynamicMappers.stream().anyMatch(mapper -> mapper.mappingType() == MappingType.LOCAL);
    }
  }

  private record DynamicMapperContext(
      Condition mapper, List<String> sourceKeys, MappingType mappingType) {}

  /** Where the marking of the value a mapper took comes from. */
  @FunctionalInterface
  private interface MarkingSource {
    MarkingPaths of(WorkflowStateEntries.Pair pair);
  }

  /** The marking of a value a mapper took from its own pool (GLOBAL, else LOCAL). */
  private static MarkingSource poolMarkingSource(
      DynamicMapperContext mapper,
      WorkflowStateEntries localEntries,
      WorkflowStateEntries globalEntries) {
    WorkflowStateEntries pool =
        mapper.mappingType() == MappingType.GLOBAL ? globalEntries : localEntries;
    return pair -> pool.markingOfValue(pair.key(), pair.value());
  }

  private boolean markingsOn() {
    return previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING);
  }

  private record WorkflowContext(
      WorkflowStateEntries localEntries, WorkflowStateEntries globalEntries) {}
}
