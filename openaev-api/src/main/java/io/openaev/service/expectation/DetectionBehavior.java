package io.openaev.service.expectation;

import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.DetectionInjectExpectation;
import io.openaev.database.model.TechnicalInjectExpectation;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectExpectationResultRepository;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.inject.service.InjectService;
import org.springframework.stereotype.Component;

/** Behavior implementation for {@link DetectionInjectExpectation}. */
@Component
public class DetectionBehavior extends AbstractTechnicalBehavior {

  public DetectionBehavior(
      CollectorService collectorService,
      InjectService injectService,
      InjectExpectationRepository injectExpectationRepository,
      InjectExpectationResultRepository injectExpectationResultRepository) {
    super(
        collectorService,
        injectService,
        injectExpectationRepository,
        injectExpectationResultRepository);
  }

  @Override
  public boolean supports(BaseInjectExpectation expectation) {
    return expectation instanceof DetectionInjectExpectation;
  }

  @Override
  public boolean supportsFormExpectationType(BaseInjectExpectation.EXPECTATION_TYPE type) {
    return type == BaseInjectExpectation.EXPECTATION_TYPE.DETECTION;
  }

  /** A payload that never ran on the target tested no detection: untested, not failed. */
  @Override
  protected boolean isUntestedAtExpiration(BaseInjectExpectation leaf) {
    return TargetExecutionProof.neverRanOnTarget(leaf);
  }

  @Override
  protected TechnicalInjectExpectation newTechnicalExpectation() {
    return new DetectionInjectExpectation();
  }
}
