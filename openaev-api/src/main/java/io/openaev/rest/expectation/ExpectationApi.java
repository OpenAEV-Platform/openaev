package io.openaev.rest.expectation;

import static io.openaev.api.expectations.mapper.InjectExpectationMapper.toOutput;
import static io.openaev.api.expectations.mapper.InjectExpectationMapper.toOutputs;
import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.utils.TxCtxScopeUtils.requireOneTenantOfScope;

import io.openaev.aop.AccessControl;
import io.openaev.api.expectations.dto.InjectExpectationOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.rest.exercise.form.InjectExpectationUpdateFromUIInput;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.inject.form.InjectExpectationBulkUpdateInput;
import io.openaev.rest.inject.form.InjectExpectationUpdateFromCollectorInput;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.InjectExpectationService;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.expectation.ExpectationVerdict;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RequiredArgsConstructor
@RestController
public class ExpectationApi extends RestBehavior {

  public static final String EXPECTATIONS_URI = "/api/expectations";
  public static final String TENANT_EXPECTATIONS_URI = TENANT_PREFIX + "/expectations";
  public static final String INJECTS_EXPECTATIONS_URI = "/api/injects/expectations";
  public static final String TENANT_INJECTS_EXPECTATIONS_URI =
      TENANT_PREFIX + "/injects/expectations";

  private final InjectExpectationService injectExpectationService;
  private final PreviewFeatureService previewFeatureService;

  @Transactional(rollbackFor = Exception.class)
  @PutMapping({EXPECTATIONS_URI + "/{expectationId}", TENANT_EXPECTATIONS_URI + "/{expectationId}"})
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.SIMULATION)
  // TxCtx scopes the transaction so the collectors table (v2-activated) is visible.
  public InjectExpectationOutput updateInjectExpectation(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable @NotBlank final String expectationId,
      @Valid @RequestBody final InjectExpectationUpdateFromUIInput input) {
    log.debug(
        "PUT expectation {} with source={} ({}), score={}",
        expectationId,
        input.getSourceId(),
        input.getSourceName(),
        input.getScore());
    return toOutput(
        injectExpectationService.updateInjectExpectation(
            expectationId, ExpectationVerdict.fromUI(input)));
  }

  @Transactional(rollbackFor = Exception.class)
  @PutMapping({
    EXPECTATIONS_URI + "/{expectationId}/{sourceId}/delete",
    TENANT_EXPECTATIONS_URI + "/{expectationId}/{sourceId}/delete"
  })
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.SIMULATION)
  public InjectExpectationOutput deleteInjectExpectationResult(
      // Unused by the handler body; TenantScopeTransactionAspect reads it to set the tenant scope
      // for this transaction.
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable @NotBlank final String expectationId,
      @PathVariable @NotBlank final String sourceId) {
    return toOutput(
        injectExpectationService.deleteInjectExpectationResult(expectationId, sourceId));
  }

  @Operation(
      summary = "Get Inject Expectations",
      description =
          "Retrieves inject expectations of agents installed on an asset. If an expiration time is provided, it will return all expectations not expired within this timeframe independently of their results. Otherwise, it will return all expectations without any result.")
  @GetMapping({INJECTS_EXPECTATIONS_URI, TENANT_INJECTS_EXPECTATIONS_URI})
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getInjectExpectationsNotFilledAndNotExpired(
      @RequireTenantSelector TxCtx ctx,
      @RequestParam(required = false, name = "expiration_time") final Integer expirationTime) {
    String tenantId = requireOneTenantOfScope(ctx);
    if (expirationTime == null) {
      return toOutputs(
          Stream.of(
                  injectExpectationService.manualExpectationsNotFill(tenantId),
                  injectExpectationService.preventionExpectationsNotFill(tenantId),
                  injectExpectationService.detectionExpectationsNotFill(tenantId))
              .flatMap(List::stream)
              .toList());
    }

    return toOutputs(
        Stream.of(
                injectExpectationService.manualExpectationsNotFillAndNotExpired(
                    tenantId, expirationTime),
                injectExpectationService.preventionExpectationsNotFillAndNotExpired(
                    tenantId, expirationTime),
                injectExpectationService.detectionExpectationsNotFillAndNotExpired(
                    tenantId, expirationTime))
            .flatMap(List::stream)
            .toList());
  }

  @Operation(
      summary = "Get Inject Expectations for a Specific Source",
      description =
          "Retrieves inject expectations that have not seen any result yet of agents installed on an asset for a given source ID.")
  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/{sourceId}",
    TENANT_INJECTS_EXPECTATIONS_URI + "/{sourceId}"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getInjectExpectationsNotFilledForSource(
      @RequireTenantSelector TxCtx ctx, @PathVariable String sourceId) {
    String tenantId = requireOneTenantOfScope(ctx);
    return toOutputs(
        Stream.concat(
                injectExpectationService.manualExpectationsNotFill(tenantId, sourceId).stream(),
                Stream.concat(
                    injectExpectationService
                        .preventionExpectationsNotFill(tenantId, sourceId)
                        .stream(),
                    injectExpectationService
                        .detectionExpectationsNotFill(tenantId, sourceId)
                        .stream()))
            .toList());
  }

  @Operation(
      summary = "Get Inject Expectations for a Specific Source",
      description =
          "Retrieves inject expectations of agents installed on an asset for a given source ID.")
  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/assets/{sourceId}",
    TENANT_INJECTS_EXPECTATIONS_URI + "/assets/{sourceId}"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getInjectExpectationsAssetsNotFilledAndNotExpiredForSource(
      @RequireTenantSelector TxCtx ctx,
      @PathVariable String sourceId,
      @RequestParam(required = false, name = "expiration_time") final Integer expirationTime) {
    String tenantId = requireOneTenantOfScope(ctx);
    if (expirationTime == null) {
      return toOutputs(
          Stream.concat(
                  injectExpectationService
                      .preventionExpectationsNotFill(tenantId, sourceId)
                      .stream(),
                  injectExpectationService
                      .detectionExpectationsNotFill(tenantId, sourceId)
                      .stream())
              .toList());
    }
    return toOutputs(
        Stream.concat(
                injectExpectationService
                    .preventionExpectationsNotFilledAndNotExpired(
                        tenantId, expirationTime, sourceId)
                    .stream(),
                injectExpectationService
                    .detectionExpectationsNotFilledAndNotExpired(tenantId, expirationTime, sourceId)
                    .stream())
            .toList());
  }

  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/prevention",
    TENANT_INJECTS_EXPECTATIONS_URI + "/prevention"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getInjectPreventionExpectationsNotFilled(
      @RequireTenantSelector TxCtx ctx) {
    String tenantId = requireOneTenantOfScope(ctx);
    return toOutputs(
        injectExpectationService.preventionExpectationsNotFill(tenantId).stream().toList());
  }

  @Operation(
      summary = "Get Inject Expectations for a Specific Source and type Prevention",
      description =
          "Retrieves inject expectations of agents installed on an asset for a given source ID and type Prevention.")
  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/prevention/{sourceId}",
    TENANT_INJECTS_EXPECTATIONS_URI + "/prevention/{sourceId}"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getInjectPreventionExpectationsNotFilledForSource(
      @RequireTenantSelector TxCtx ctx, @PathVariable String sourceId) {
    String tenantId = requireOneTenantOfScope(ctx);
    List<InjectExpectationOutput> results =
        toOutputs(
            injectExpectationService.preventionExpectationsNotFill(tenantId, sourceId).stream()
                .toList());
    log.debug(
        "GET prevention expectations for source {} (tenant {}): {} pending",
        sourceId,
        tenantId,
        results.size());
    return results;
  }

  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/detection",
    TENANT_INJECTS_EXPECTATIONS_URI + "/detection"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getInjectDetectionExpectationsNotFilled(
      @RequireTenantSelector TxCtx ctx) {
    String tenantId = requireOneTenantOfScope(ctx);
    return toOutputs(
        injectExpectationService.detectionExpectationsNotFill(tenantId).stream().toList());
  }

  @Operation(
      summary = "Get Inject Expectations for a Specific Source and type Detection",
      description =
          "Retrieves inject expectations of agents installed on an asset for a given source ID and type detection.")
  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/detection/{sourceId}",
    TENANT_INJECTS_EXPECTATIONS_URI + "/detection/{sourceId}"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getInjectDetectionExpectationsNotFilledForSource(
      @RequireTenantSelector TxCtx ctx, @PathVariable String sourceId) {
    String tenantId = requireOneTenantOfScope(ctx);
    List<InjectExpectationOutput> results =
        toOutputs(
            injectExpectationService.detectionExpectationsNotFill(tenantId, sourceId).stream()
                .toList());
    log.debug(
        "GET detection expectations for source {} (tenant {}): {} pending",
        sourceId,
        tenantId,
        results.size());
    return results;
  }

  @Operation(
      summary = "Get Logging Inject Expectations for a Specific Source",
      description =
          "Retrieves the Logging inject expectations (agent and agentless targets) not yet answered by"
              + " a given source, with their signatures. Returns an empty list while the Logging"
              + " expectation feature is disabled.")
  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/logging/{sourceId}",
    TENANT_INJECTS_EXPECTATIONS_URI + "/logging/{sourceId}"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getInjectLoggingExpectationsNotFilledForSource(
      @RequireTenantSelector(refuseAmbiguousCaller = false) TxCtx ctx,
      @PathVariable String sourceId) {
    // An empty list, not an error, while the flag is off, whatever the scope: collectors poll this
    // route unconditionally and must simply find nothing to answer.
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION)) {
      return List.of();
    }
    String tenantId = requireOneTenantOfScope(ctx);
    return toOutputs(injectExpectationService.loggingExpectationsNotFill(tenantId, sourceId));
  }

  @Operation(
      summary = "Get agent hijacking expectations for a source",
      description =
          "Pending player-level AGENT_HIJACKING expectations not yet answered by the source; empty"
              + " while the feature is disabled.")
  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/agent-hijacking/{sourceId}",
    TENANT_INJECTS_EXPECTATIONS_URI + "/agent-hijacking/{sourceId}"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  public List<InjectExpectationOutput> getAgentHijackingExpectationsNotFilledForSource(
      @RequireTenantSelector(refuseAmbiguousCaller = false) TxCtx ctx,
      @PathVariable String sourceId) {
    // An empty list while the flag is off, like the logging feed: collectors poll unconditionally.
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.AGENT_HIJACKING_EXPECTATION)) {
      return List.of();
    }
    String tenantId = requireOneTenantOfScope(ctx);
    return toOutputs(
        injectExpectationService.agentHijackingExpectationsNotFill(tenantId, sourceId));
  }

  @Operation(
      summary = "Get agentless AI defense Inject Expectations for a Specific Source",
      description =
          "Retrieves agentless DETECTION/PREVENTION inject expectations not yet filled for a given source ID. Used by AI defense collectors (LLM firewall / guardrail) to validate AI adversarial injects, whose targets are AI models/agents rather than endpoints with an installed agent.")
  @GetMapping({
    INJECTS_EXPECTATIONS_URI + "/ai/{sourceId}",
    TENANT_INJECTS_EXPECTATIONS_URI + "/ai/{sourceId}"
  })
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.SIMULATION)
  @Transactional
  // TxCtx scopes the transaction so the collectors table (v2-activated) is visible: the feed's
  // expected-security-platforms guard reads collectors natively, and without a scope the guard is
  // fail-closed empty, silently dropping every platform-restricted expectation (#7014).
  public List<InjectExpectationOutput> getAiDefenseExpectationsNotFilledForSource(
      @RequireTenantSelector TxCtx ctx, @PathVariable String sourceId) {
    String tenantId = requireOneTenantOfScope(ctx);
    return toOutputs(injectExpectationService.aiDefenseExpectationsNotFill(tenantId, sourceId));
  }

  @Operation(
      summary = "Update Inject Expectation",
      description = "Update Inject expectation from an external source, e.g., EDR collector.")
  @PutMapping({
    INJECTS_EXPECTATIONS_URI + "/{expectationId}",
    TENANT_INJECTS_EXPECTATIONS_URI + "/{expectationId}"
  })
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  // TxCtx scopes the transaction so the collectors table (v2-activated) is visible.
  public InjectExpectationOutput updateInjectExpectation(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable @NotBlank final String expectationId,
      @Valid @RequestBody @NotNull InjectExpectationUpdateFromCollectorInput input) {
    return toOutput(
        injectExpectationService.updateInjectExpectationFromCollector(expectationId, input));
  }

  @Operation(
      summary = "Bulk Update Inject Expectation",
      description = "Bulk Update Inject expectation from an external source, e.g., EDR collector.")
  @PutMapping({INJECTS_EXPECTATIONS_URI + "/bulk", TENANT_INJECTS_EXPECTATIONS_URI + "/bulk"})
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.SIMULATION)
  @Transactional(rollbackFor = Exception.class)
  // TxCtx scopes the transaction so the collectors table (v2-activated) is visible.
  public void updateInjectExpectation(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @Valid @RequestBody @NotNull InjectExpectationBulkUpdateInput inputs) {
    injectExpectationService.bulkUpdateInjectExpectation(inputs.getInputs());
  }
}
