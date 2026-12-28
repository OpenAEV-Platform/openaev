package io.openaev.api.stix_process;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.User;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.UserService;
import io.openaev.service.stix.StixService;
import io.openaev.service.stix.error.BundleValidationError;
import io.openaev.utils.TransientFailures;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping({StixApi.STIX_URI, StixApi.TENANT_STIX_URI})
@Tag(name = "STIX API", description = "Operations related to STIX bundles")
public class StixApi extends RestBehavior {

  public static final String STIX_URI = "/api/stix";
  public static final String TENANT_STIX_URI = TENANT_PREFIX + "/stix";
  public static final String DRAFT_SKIPPED_MESSAGE =
      "Coverage is in an OpenCTI draft: OpenAEV builds its scenario when the draft is validated";
  static final String RETRY_MESSAGE = "Bundle not processed for now, send it again";
  private final StixService stixService;
  private final OpenCTIConnectorService openCTIService;
  private final TenantWriteScopeResolver writeScopeResolver;
  private final UserService userService;

  @PostMapping(
      value = "/process-bundle",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  // Opens no transaction: it would hold its connection while the coverage waits for its lock and
  // while OpenCTI answers. SecurityCoverageImportService opens one under the lock.
  @Transactional(propagation = Propagation.SUPPORTS)
  @Operation(
      summary = "Process a STIX bundle",
      description =
          "Processes a STIX bundle and generates related entities such as Scenarios and Injects.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description =
            "STIX bundle processed, or refused for good: the refusal is reported on the OpenCTI"
                + " work"),
    @ApiResponse(responseCode = "400", description = "The request is not an OpenCTI event"),
    @ApiResponse(
        responseCode = "503",
        description =
            "Nothing was written (coverage already being processed, database unavailable): send the"
                + " bundle again")
  })
  @AccessControl(actionPerformed = Action.PROCESS, resourceType = ResourceType.STIX_BUNDLE)
  public ResponseEntity<?> processBundle(TxCtx ctx, @RequestBody @Validated CTIEvent ctiEvent) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    String workId = ctiEvent.getInternal().getWorkId();
    String stixBundle = ctiEvent.getEvent().getStixObjects();
    // Resolved here, where the caller is authenticated: the service records it as the scheduler of
    // the scenario and must not read it from the security context, which a background worker lacks.
    User caller = userService.currentUser();

    log.debug("STIX bundle received from OpenCTI (workId={}). bundle={}", workId, stixBundle);

    // OpenAEV has no draft concept: a coverage that only exists in an unvalidated OpenCTI draft
    // must not build, schedule or run anything. Draft validation writes the coverage to the live
    // graph, which triggers the enrichment again without a draft id; the scenario is built then.
    if (ctiEvent.getInternal().isInDraft()) {
      log.info(
          "STIX bundle from an OpenCTI draft skipped (workId={}, draftId={}, trigger={})",
          workId,
          ctiEvent.getInternal().getDraftId(),
          ctiEvent.getInternal().getTrigger());
      openCTIService.acknowledgeReceivedOfCoverage(
          workId, "OpenAEV ready to process the operation", tenantId);
      openCTIService.acknowledgeProcessedOfCoverage(workId, DRAFT_SKIPPED_MESSAGE, false, tenantId);
      return ResponseEntity.ok(new BundleImportReport(null, DRAFT_SKIPPED_MESSAGE));
    }

    try {
      openCTIService.acknowledgeReceivedOfCoverage(
          workId, "OpenAEV ready to process the operation", tenantId);

      Scenario scenario = stixService.processBundle(ctx, stixBundle, caller);

      openCTIService.acknowledgeProcessedOfCoverage(
          workId, "Coverage successfully created or updated", false, tenantId);
      return ResponseEntity.ok(
          new BundleImportReport(
              scenario.getId(), stixService.generateBundleImportReport(scenario)));
    } catch (BundleValidationError e) {
      // OCTI-specific behaviour
      // in the case of a Bundle validation error,
      // we will submit to the specific behaviour of the OCTI worker which is unable
      // to recover in the event of a permanent error.
      // we will signal the failure with a log in the OAEV process and an "isError" ack
      // for OpenCTI
      log.error(
          "OpenAEV did not process this STIX bundle due to processing rules (workId={}). bundle={}",
          workId,
          stixBundle,
          e);
      openCTIService.acknowledgeProcessedOfCoverage(
          workId,
          "OpenAEV did not process this STIX bundle due to processing rules: %s"
              .formatted(e.getMessage()),
          true,
          tenantId);
      // here we explicitly return a status of HTTP 200 OK
      // it's a silent error
      return ResponseEntity.status(HttpStatus.OK).build();
    } catch (Exception e) {
      if (TransientFailures.isTransient(e)) {
        // The OpenCTI worker sends the bundle again on any status but 200 and 202: the work is not
        // over, so it is not acknowledged as processed.
        log.warn(
            "STIX bundle not processed for now, OpenCTI will send it again (workId={}): {}",
            workId,
            e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(new BundleImportReport(null, RETRY_MESSAGE));
      }
      // The same bundle would fail the same way each time: an error status would bring it back
      // forever and hold up the coverages queued behind it. The failure is reported on the work.
      log.error(
          "An error occurred while processing STIX bundle (workId={}). bundle={}",
          workId,
          stixBundle,
          e);
      openCTIService.acknowledgeProcessedOfCoverage(
          workId,
          "An error occurred while processing STIX bundle: %s".formatted(e.getMessage()),
          true,
          tenantId);
      return ResponseEntity.status(HttpStatus.OK).build();
    }
  }

  public record BundleImportReport(String scenarioId, String importSummary) {}
}
