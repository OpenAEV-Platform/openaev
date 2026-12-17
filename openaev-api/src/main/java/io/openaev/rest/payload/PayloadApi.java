package io.openaev.rest.payload;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.api.asset.dto.SecurityPlatformSimpleOutput;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawDocument;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.payload.contract_output_element.ContractOutputElementInitializer;
import io.openaev.rest.payload.form.*;
import io.openaev.rest.payload.output.PayloadOutput;
import io.openaev.rest.payload.service.*;
import io.openaev.service.detection_remediation.DetectionRemediationService;
import io.openaev.utils.mapper.PayloadMapper;
import io.openaev.utils.mapper.SecurityPlatformMapper;
import io.openaev.utils.pagination.SearchPaginationInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@Deprecated(
    since = "Remove after closing https://github.com/OpenAEV-Platform/client-python/issues/211")
public class PayloadApi extends RestBehavior {

  public static final String PAYLOAD_URI = "/api/payloads";
  public static final String TENANT_PAYLOAD_URI = TENANT_PREFIX + "/payloads";

  private final PayloadService payloadService;
  private final PayloadCreationService payloadCreationService;
  private final PayloadUpdateService payloadUpdateService;
  private final PayloadUpsertService payloadUpsertService;
  private final DocumentService documentService;
  private final DetectionRemediationService detectionRemediationService;
  private final PayloadMapper payloadMapper;
  private final TenantWriteScopeResolver writeScopeResolver;

  @PostMapping({PAYLOAD_URI + "/search", TENANT_PAYLOAD_URI + "/search"})
  @Transactional
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.PAYLOAD)
  public Page<Payload> payloads(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    Page<Payload> payloads = this.payloadService.searchPayloads(ctx, searchPaginationInput);
    ContractOutputElementInitializer.initializeFromPayloads(payloads);
    return payloads;
  }

  @GetMapping({PAYLOAD_URI + "/{payloadId}", TENANT_PAYLOAD_URI + "/{payloadId}"})
  @Transactional
  @AccessControl(
      resourceId = "#payloadId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.PAYLOAD)
  public PayloadOutput payload(TxCtx ctx, @PathVariable String payloadId) {
    PayloadService.PayloadWithRelatedEntities payloadWithRelatedEntities =
        payloadService.findPayloadWithRelatedEntities(payloadId);
    ContractOutputElementInitializer.initializeFromPayload(payloadWithRelatedEntities.payload());
    return payloadMapper.toPayloadOutput(
        payloadWithRelatedEntities.payload(),
        payloadWithRelatedEntities.attackPatternIds(),
        payloadWithRelatedEntities.domainIds(),
        payloadWithRelatedEntities.tagIds());
  }

  @PostMapping({PAYLOAD_URI, TENANT_PAYLOAD_URI})
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.PAYLOAD)
  @Transactional(rollbackFor = Exception.class)
  public PayloadOutput createPayload(
      // resolves the tenant the new payload is attributed to, and signals the transaction
      // aspect so the read of the v2-scoped `injectors` table inside
      // PayloadService#synchroniseInjectorContractBasedOnPayload (via
      // InjectorRepository#findAllByPayloads) resolves the caller's tenant scope. A caller of
      // several tenants names the tenant to write in.
      TxCtx ctx, @Valid @RequestBody PayloadCreateInput input) {
    PayloadCreationService.PayloadInjectorContractCreationResult result =
        this.payloadCreationService.createPayload(ctx, input);
    ContractOutputElementInitializer.initializeFromPayload(result.payload());
    return payloadService.convertPayloadInjectorContractCreationToPayloadOutput(result);
  }

  @PutMapping({PAYLOAD_URI + "/{payloadId}", TENANT_PAYLOAD_URI + "/{payloadId}"})
  @AccessControl(
      resourceId = "#payloadId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.PAYLOAD)
  @Transactional(rollbackFor = Exception.class)
  public PayloadOutput updatePayload(
      // unused directly: same reason as createPayload.
      TxCtx ctx,
      @NotBlank @PathVariable final String payloadId,
      @Valid @RequestBody PayloadUpdateInput input) {
    PayloadUpdateService.PayloadSaveResult result =
        this.payloadUpdateService.saveVersion(payloadId, input);
    ContractOutputElementInitializer.initializeFromPayload(result.payload());
    PayloadOutput output =
        payloadService.convertPayloadInjectorContractCreationToPayloadOutput(result.creation());
    // Payload approval: the approved version the new one replaces, so the saver can move its
    // injects.
    if (result.newVersion()) {
      output.setPreviousVersionId(result.previous().getId());
      output.setPreviousVersionUsages(result.previousUsages());
    }
    return output;
  }

  @PostMapping({
    PAYLOAD_URI + "/{payloadId}/duplicate",
    TENANT_PAYLOAD_URI + "/{payloadId}/duplicate"
  })
  @AccessControl(
      resourceId = "#payloadId",
      actionPerformed = Action.DUPLICATE,
      resourceType = ResourceType.PAYLOAD)
  @Transactional(rollbackFor = Exception.class)
  public PayloadOutput duplicatePayload(TxCtx ctx, @NotBlank @PathVariable final String payloadId) {
    // The copy takes the tenant of its origin, read in the request scope. The resolver refuses a
    // scope of several tenants, so a copy never lands in a tenant the caller did not choose.
    writeScopeResolver.tenantForWrite(ctx, null);
    PayloadCreationService.PayloadInjectorContractCreationResult result =
        this.payloadService.duplicate(payloadId);
    ContractOutputElementInitializer.initializeFromPayload(result.payload());
    return payloadService.convertPayloadInjectorContractCreationToPayloadOutput(result);
  }

  @PostMapping({PAYLOAD_URI + "/upsert", TENANT_PAYLOAD_URI + "/upsert"})
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.PAYLOAD)
  @Transactional(rollbackFor = Exception.class)
  public Payload upsertPayload(
      // the caller's single tenant; a caller of several tenants names one
      TxCtx ctx, @Valid @RequestBody PayloadUpsertInput input) {
    Payload payload = this.payloadUpsertService.upsertPayload(ctx, input);
    ContractOutputElementInitializer.initializeFromPayload(payload);
    return payload;
  }

  @DeleteMapping({PAYLOAD_URI + "/{payloadId}", TENANT_PAYLOAD_URI + "/{payloadId}"})
  @Transactional
  @AccessControl(
      resourceId = "#payloadId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.PAYLOAD)
  public void deletePayload(TxCtx ctx, @PathVariable String payloadId) {
    payloadService.delete(payloadId);
  }

  // Without a selector, the caller's single tenant, or the default tenant for a caller of several
  // tenants that include it.
  @PostMapping({PAYLOAD_URI + "/deprecate", TENANT_PAYLOAD_URI + "/deprecate"})
  @AccessControl(actionPerformed = Action.WRITE, resourceType = ResourceType.PAYLOAD)
  @Transactional(rollbackFor = Exception.class)
  public void deprecateNonProcessedPayloadsByCollector(
      @RequireTenantSelector TxCtx ctx, @Valid @RequestBody PayloadsDeprecateInput input) {
    this.payloadService.deprecateNonProcessedPayloadsByCollector(
        ctx, input.collectorId(), input.processedPayloadExternalIds());
  }

  @GetMapping({
    PAYLOAD_URI + "/{payloadId}/documents",
    TENANT_PAYLOAD_URI + "/{payloadId}/documents"
  })
  @AccessControl(
      resourceId = "#payloadId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.PAYLOAD)
  @Operation(summary = "Get the Documents used in a payload")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(responseCode = "200", description = "The list of Documents used in a payload")
      })
  public List<RawDocument> documentsFromPayload(TxCtx ctx, @PathVariable String payloadId) {
    return documentService.documentsForPayload(ctx, payloadId);
  }

  @GetMapping({
    PAYLOAD_URI + "/{payloadId}/security-platforms",
    TENANT_PAYLOAD_URI + "/{payloadId}/security-platforms"
  })
  @AccessControl(
      resourceId = "#payloadId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.PAYLOAD)
  @Operation(summary = "Get the Security platforms used in a payload remediation")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "The list of Security platforms used in a payload remediation")
      })
  public List<SecurityPlatformSimpleOutput> securityPlatformsFromPayload(
      TxCtx ctx, @PathVariable String payloadId) {
    return SecurityPlatformMapper.toSimpleOutputs(
        detectionRemediationService.securityPlatformsForPayload(payloadId));
  }
}
