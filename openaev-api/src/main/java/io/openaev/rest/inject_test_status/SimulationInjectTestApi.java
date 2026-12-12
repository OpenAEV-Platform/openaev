package io.openaev.rest.inject_test_status;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.database.specification.InjectSpecification.fromSimulation;
import static io.openaev.database.specification.InjectSpecification.testable;
import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.rest.exercise.ExerciseApi.TENANT_EXERCISE_URI;

import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.Grant;
import io.openaev.database.model.Inject;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.inject.form.InjectBulkProcessingInput;
import io.openaev.rest.inject.output.InjectTestStatusOutput;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.service.InjectTestStatusService;
import io.openaev.service.UserService;
import io.openaev.utils.mapper.InjectStatusMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class SimulationInjectTestApi extends RestBehavior {

  private final InjectTestStatusService injectTestStatusService;
  private final InjectService injectService;
  private final UserService userService;
  private final InjectStatusMapper injectStatusMapper;

  /**
   * @deprecated since 1.16.0, forRemoval = true
   * @see #findExercisePageInjectTests
   */
  @PostMapping({
    "/api/exercise/{simulationId}/injects/test",
    TENANT_PREFIX + "/exercise/{simulationId}/injects/test"
  })
  @Transactional
  @AccessControl(
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION,
      resourceId = "#simulationId")
  public Page<InjectTestStatusOutput> findAllExerciseInjectTests(
      TxCtx ctx,
      @PathVariable @NotBlank String simulationId,
      @RequestBody @Valid SearchPaginationInput searchPaginationInput) {
    return injectTestStatusService.findAllInjectTestsByExerciseId(
        simulationId, searchPaginationInput);
  }

  @PostMapping({
    EXERCISE_URI + "/{simulationId}/injects/test/search",
    TENANT_EXERCISE_URI + "/{simulationId}/injects/test/search"
  })
  @Transactional
  @AccessControl(
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION,
      resourceId = "#simulationId")
  public Page<InjectTestStatusOutput> findExercisePageInjectTests(
      TxCtx ctx,
      @PathVariable @NotBlank String simulationId,
      @RequestBody @Valid SearchPaginationInput searchPaginationInput) {
    return injectTestStatusService.findAllInjectTestsByExerciseId(
        simulationId, searchPaginationInput);
  }

  @Transactional(rollbackFor = Exception.class)
  @GetMapping({
    EXERCISE_URI + "/{simulationId}/injects/{injectId}/test",
    TENANT_EXERCISE_URI + "/{simulationId}/injects/{injectId}/test"
  })
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.SIMULATION)
  public InjectTestStatusOutput testInject(
      // The TxCtx parameter is not used directly; it signals the transaction aspect to set the
      // tenant scope for this read (testInject reads Inject#getInjector()/getFirstInjector()).
      TxCtx ctx,
      @PathVariable @NotBlank String simulationId,
      @PathVariable @NotBlank String injectId)
      throws Exception {
    return injectTestStatusService.testInjectOfSimulation(simulationId, injectId);
  }

  @Transactional(rollbackFor = Exception.class)
  @GetMapping({
    EXERCISE_URI + "/injects/test/{testId}",
    TENANT_EXERCISE_URI + "/injects/test/{testId}"
  })
  // The route names no simulation: the service checks the read right on the simulation of the test.
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.SIMULATION)
  public InjectTestStatusOutput findInjectTestStatus(
      TxCtx ctx, @PathVariable @NotBlank String testId) {
    return injectStatusMapper.toInjectTestStatusOutput(
        injectTestStatusService.findInjectTestStatusOfSimulation(
            ctx, userService.currentUser(), testId));
  }

  @Transactional(rollbackFor = Exception.class)
  @DeleteMapping({
    EXERCISE_URI + "/{simulationId}/injects/test/{testId}",
    TENANT_EXERCISE_URI + "/{simulationId}/injects/test/{testId}"
  })
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  public void deleteInjectTest(
      TxCtx ctx, @PathVariable @NotBlank String simulationId, @PathVariable String testId) {
    injectTestStatusService.deleteInjectTestOfSimulation(simulationId, testId);
  }

  @Operation(
      description = "Bulk tests of injects",
      tags = {"Injects", "Tests"})
  @Transactional(rollbackFor = Exception.class)
  @PostMapping({
    EXERCISE_URI + "/{simulationId}/injects/test",
    TENANT_EXERCISE_URI + "/{simulationId}/injects/test"
  })
  @AccessControl(
      resourceId = "#simulationId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.SIMULATION)
  @LogExecutionTime
  public List<InjectTestStatusOutput> bulkTestInject(
      // The TxCtx parameter sets the tenant scope (bulkTestInjects reads Inject#getInjector()/
      // getFirstInjector() per inject) and the tenant of the bulk operation it reports.
      TxCtx ctx,
      @PathVariable @NotBlank String simulationId,
      @RequestBody @Valid final InjectBulkProcessingInput input) {

    // Control and format inputs
    if (!simulationId.equals(input.getSimulationOrScenarioId())) {
      throw new BadRequestException(
          "Provided simulation ID does not match the input simulation ID");
    }
    if (CollectionUtils.isEmpty(input.getInjectIDsToProcess())
        && input.getSearchPaginationInput() == null) {
      throw new BadRequestException(
          "Either search_pagination_input or inject_ids_to_process must be provided");
    }

    // Specification building
    Specification<Inject> filterSpecifications =
        this.injectService
            .getInjectSpecification(ctx, input, Grant.GRANT_TYPE.PLANNER)
            .and(fromSimulation(simulationId))
            .and(testable());

    // Services calls
    // Bulk test
    return injectTestStatusService.bulkTestInjects(ctx, filterSpecifications);
  }
}
