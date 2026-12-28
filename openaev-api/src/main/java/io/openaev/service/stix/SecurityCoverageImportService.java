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

/**
 * Processes one security coverage at a time per STIX id, without holding a database connection
 * while it waits for its turn or calls OpenCTI.
 *
 * <p>Never {@code @Transactional}, and never called from a transaction: the connection would be
 * taken before the lock, and coverages waiting for each other would empty the pool.
 */
@Service
@RequiredArgsConstructor
public class SecurityCoverageImportService {

  /** Well under the 300 seconds after which OpenCTI gives up on the request and sends it again. */
  private static final long LOCK_TIMEOUT_MS = 30_000;

  private final SecurityCoverageService securityCoverageService;
  private final OpenCTIConnectorService openCTIConnectorService;

  /**
   * Creates or updates the coverage and its scenario in one transaction, then gives OpenCTI the
   * link to the scenario. The lock covers the push, so that the link of an older version of the
   * coverage never overwrites the one of a newer version.
   *
   * @throws io.openaev.aop.lock.LockAcquisitionException if the coverage is still being processed
   *     when the wait ends: nothing was written, the bundle has to be sent again
   * @throws ConnectorError if the tenant has no active connector (nothing was written), or if the
   *     link could not be pushed (the scenario is committed)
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
