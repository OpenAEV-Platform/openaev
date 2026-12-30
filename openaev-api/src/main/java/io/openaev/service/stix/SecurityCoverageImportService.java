package io.openaev.service.stix;

import io.openaev.aop.lock.Lock;
import io.openaev.aop.lock.LockResourceType;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Scenario;
import io.openaev.database.model.User;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.opencti.errors.ConnectorError;
import io.openaev.service.stix.SecurityCoverageService.ProcessedCoverage;
import io.openaev.service.stix.error.BundleValidationError;
import io.openaev.stix.objects.Bundle;
import io.openaev.stix.objects.ObjectBase;
import io.openaev.stix.parsing.ParsingException;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Imports a security coverage under its lock; never call it from a transaction. */
@Service
@RequiredArgsConstructor
public class SecurityCoverageImportService {

  /** Well under the 300 seconds after which OpenCTI sends the request again. */
  private static final long LOCK_TIMEOUT_MS = 30_000;

  private final SecurityCoverageService securityCoverageService;
  private final OpenCTIConnectorService openCTIConnectorService;

  /**
   * Creates or updates the coverage and its scenario, then pushes the scenario link to OpenCTI.
   *
   * @throws io.openaev.aop.lock.LockAcquisitionException if the lock wait ends, nothing written
   * @throws ConnectorError if no connector is active, or if the link push fails after the commit
   */
  @Lock(
      type = LockResourceType.SECURITY_COVERAGE,
      key = "#securityCoverageStixId",
      timeout = LOCK_TIMEOUT_MS,
      errorMessage = "This security coverage is already being processed")
  public Scenario importSecurityCoverage(
      TxCtx ctx,
      String securityCoverageStixId,
      ObjectBase securityCoverageObj,
      Bundle bundle,
      User caller)
      throws ParsingException, BundleValidationError, ConnectorError, IOException {
    ProcessedCoverage processed =
        securityCoverageService.handleSecurityCoverageProcessing(
            ctx, securityCoverageStixId, securityCoverageObj, bundle, caller);
    Scenario scenario = processed.scenario();
    if (processed.linkBundle().isPresent()) {
      try {
        openCTIConnectorService.pushSecurityCoverageStixBundle(
            processed.linkBundle().get(), scenario.getTenant().getId());
      } catch (ConnectorError | IOException | RuntimeException e) {
        throw new ConnectorError(
            "The scenario %s was created or updated, but its link could not be sent to OpenCTI: %s"
                .formatted(scenario.getId(), e.getMessage()),
            e);
      }
    }
    return scenario;
  }
}
