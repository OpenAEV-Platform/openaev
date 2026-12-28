package io.openaev.processor.core;

import static io.openaev.service.expectation.LoggingExpectationBackfillService.LOGGING_TRIGGERS;

import io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tenant;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.DataPackService;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.expectation.LoggingExpectationBackfillService;
import io.openaev.service.expectation.LoggingExpectationBackfillService.Backfilled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * One-shot migration giving the Logging expectation to the payloads created by hand before it
 * existed, and to their injects and chaining steps, so that they behave like the payloads created
 * since.
 *
 * <p>A manual payload expecting Detection or Prevention gets Logging, with the security platforms
 * of its Detection (as the payload form does), and its contract is rebuilt: Logging becomes one of
 * its predefined expectations. Every version of the payload is updated in place, without a new
 * version number. Its injects and step templates then get the contract's Logging expectation
 * through {@link LoggingExpectationBackfillService}, except those of finished or canceled
 * simulations. Past results are untouched: only the definitions change.
 *
 * <p>Imported payloads and external injectors are left out: their collectors and injectors rewrite
 * their contracts, and add Logging themselves once they support it.
 *
 * <p>While the Logging preview feature is off, the migration does nothing and is not recorded, so
 * it runs at the first startup with the feature on.
 */
@Component
@Slf4j
public class V20261119_Add_logging_expectation_to_manual_payloads extends RuntimeMigration {

  private final PreviewFeatureService previewFeatureService;
  private final PayloadService payloadService;
  private final LoggingExpectationBackfillService loggingExpectationBackfillService;

  public V20261119_Add_logging_expectation_to_manual_payloads(
      DataPackService dataPackService,
      PreviewFeatureService previewFeatureService,
      PayloadService payloadService,
      LoggingExpectationBackfillService loggingExpectationBackfillService) {
    super(dataPackService);
    this.previewFeatureService = previewFeatureService;
    this.payloadService = payloadService;
    this.loggingExpectationBackfillService = loggingExpectationBackfillService;
  }

  @Override
  protected boolean doMigrate(Tenant tenant) {
    String tenantId = tenant.getId();
    // Without a payload injector the contracts cannot be rebuilt: checked before any change, so
    // the migration is not recorded and runs again at the next startup.
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION)
        || !payloadService.hasPayloadInjector(tenantId)) {
      return false;
    }
    List<String> payloadIds =
        payloadService.findAllBySource(tenantId, Payload.PAYLOAD_SOURCE.MANUAL).stream()
            .filter(this::needsLogging)
            .map(Payload::getId)
            .toList();

    int payloads = 0;
    int injects = 0;
    int steps = 0;
    for (String payloadId : payloadIds) {
      // Re-fetch inside the loop: synchroniseInjectorContractBasedOnPayload clears the
      // persistence context, which detaches the entities loaded before.
      Optional<InjectorContract> loggingContract =
          addLogging(payloadService.payload(tenantId, payloadId));
      payloads++;
      if (loggingContract.isPresent()) {
        Backfilled backfilled =
            loggingExpectationBackfillService.addLogging(tenantId, loggingContract.get());
        injects += backfilled.injects();
        steps += backfilled.steps();
      }
    }

    if (payloads > 0) {
      log.info(
          "Added Logging to {} manual payload(s), {} inject(s) and {} chaining step(s) for tenant"
              + " {}.",
          payloads,
          injects,
          steps,
          tenantId);
    }
    return true;
  }

  private boolean needsLogging(Payload payload) {
    List<EXPECTATION_TYPE> expectations =
        payload.getExpectations() == null ? List.of() : Arrays.asList(payload.getExpectations());
    return !expectations.contains(EXPECTATION_TYPE.LOGGING)
        && expectations.stream().anyMatch(LOGGING_TRIGGERS::contains);
  }

  /**
   * Adds Logging to the payload and rebuilds its contract. Returns the rebuilt contract when it
   * offers Logging as a predefined expectation, empty when the payload has no contract: no inject
   * can use it then.
   */
  private Optional<InjectorContract> addLogging(Payload payload) {
    List<EXPECTATION_TYPE> expectations = new ArrayList<>(Arrays.asList(payload.getExpectations()));
    expectations.add(EXPECTATION_TYPE.LOGGING);
    payload.setExpectations(expectations.toArray(EXPECTATION_TYPE[]::new));
    Map<EXPECTATION_TYPE, List<SecurityPlatform.SECURITY_PLATFORM_TYPE>> platforms =
        new HashMap<>(
            payload.getExpectedSecurityPlatforms() == null
                ? Map.of()
                : payload.getExpectedSecurityPlatforms());
    List<SecurityPlatform.SECURITY_PLATFORM_TYPE> detectionPlatforms =
        platforms.get(EXPECTATION_TYPE.DETECTION);
    if (detectionPlatforms != null && !detectionPlatforms.isEmpty()) {
      platforms.put(EXPECTATION_TYPE.LOGGING, new ArrayList<>(detectionPlatforms));
    }
    payload.setExpectedSecurityPlatforms(platforms);
    return payloadService
        .saveAndRebuildContract(payload)
        .filter(loggingExpectationBackfillService::offersLogging);
  }
}
