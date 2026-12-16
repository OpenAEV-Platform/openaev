package io.openaev.opencti.service;

import io.openaev.context.TxCtx;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.User;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.service.stix.StixService;
import io.openaev.service.stix.error.BundleValidationError;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RequestBody;

@Service
@RequiredArgsConstructor
@Slf4j
public class OpenCTIEnrichmentService {
  public static final String DRAFT_SKIPPED_MESSAGE =
      "Coverage is in an OpenCTI draft: OpenAEV builds its scenario when the draft is validated";
  private final OpenCTIConnectorService openCTIConnectorService;
  private final StixService stixService;

  /**
   * Process a STIX bundle transmitted within a CTI event from OpenCTI. Creates a scenario from STIX
   * objects. NOTE: this method swallows all exceptions.
   *
   * @param ctx Tenant context
   * @param ctiEvent the deserialised CTI event from OpenCTI
   * @param tenantId the tenant in which to operate
   * @param caller the calling user that will be associated with the bundle processing
   * @return an object containing the created scenario ID and other metadata
   */
  public BundleImportReport processBundle(
      TxCtx ctx, @RequestBody @Validated CTIEvent ctiEvent, String tenantId, User caller) {
    String workId = ctiEvent.getInternal().getWorkId();
    String stixBundle = ctiEvent.getEvent().getStixObjects();

    log.debug("STIX bundle received from OpenCTI (workId={}). bundle={}", workId, stixBundle);
    openCTIConnectorService.acknowledgeReceivedOfCoverage(
        workId, "OpenAEV ready to process the operation", tenantId);

    // OpenAEV has no draft concept: a coverage that only exists in an unvalidated OpenCTI draft
    // must not build, schedule or run anything. Draft validation writes the coverage to the live
    // graph, which triggers the enrichment again without a draft id; the scenario is built then.
    if (ctiEvent.getInternal().isInDraft()) {
      log.info(
          "STIX bundle from an OpenCTI draft skipped (workId={}, draftId={}, trigger={})",
          workId,
          ctiEvent.getInternal().getDraftId(),
          ctiEvent.getInternal().getTrigger());
      openCTIConnectorService.acknowledgeProcessedOfCoverage(
          workId, DRAFT_SKIPPED_MESSAGE, false, tenantId);
      return new BundleImportReport(null, DRAFT_SKIPPED_MESSAGE);
    }

    try {
      Scenario scenario = stixService.processBundle(ctx, stixBundle, caller);

      openCTIConnectorService.acknowledgeProcessedOfCoverage(
          workId, "Coverage successfully created or updated", false, tenantId);
      return new BundleImportReport(
          scenario.getId(), stixService.generateBundleImportReport(scenario));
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
      openCTIConnectorService.acknowledgeProcessedOfCoverage(
          workId,
          "OpenAEV did not process this STIX bundle due to processing rules: %s"
              .formatted(e.getMessage()),
          true,
          tenantId);
      // here we explicitly return a status of HTTP 200 OK
      // it's a silent error
    } catch (Exception e) {
      log.error(
          "An error occurred while processing STIX bundle (workId={}). bundle={}",
          workId,
          stixBundle,
          e);
      openCTIConnectorService.acknowledgeProcessedOfCoverage(
          workId,
          "An error occurred while processing STIX bundle: %s".formatted(e.getMessage()),
          true,
          tenantId);
    }
    return null;
  }

  public record BundleImportReport(String scenarioId, String importSummary) {}
}
