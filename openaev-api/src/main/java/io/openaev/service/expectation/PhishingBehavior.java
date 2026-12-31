package io.openaev.service.expectation;

import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Collector;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectExpectationResult;
import io.openaev.database.model.ManualInjectExpectation;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectExpectationResultRepository;
import io.openaev.injectors.phishing.PhishingContract;
import io.openaev.model.inject.form.Expectation;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Specialized manual behavior for phishing injects.
 *
 * <p>Phishing uses MANUAL expectations, left unscored at send time: a click or a submission fails
 * them, silence until expiry means the recipient resisted.
 */
@Component
@Order(0)
public class PhishingBehavior extends ManualBehavior {

  public PhishingBehavior(
      InjectExpectationRepository injectExpectationRepository,
      InjectExpectationResultRepository injectExpectationResultRepository) {
    super(injectExpectationRepository, injectExpectationResultRepository);
  }

  @Override
  public boolean supports(BaseInjectExpectation expectation) {
    if (!(expectation instanceof ManualInjectExpectation)) {
      return false;
    }
    return expectation.getInject() != null
        && PhishingContract.TYPE.equals(expectation.getInject().getType());
  }

  @Override
  public boolean supportsFormExpectation(Expectation formExpectation, Inject inject) {
    return formExpectation.getType() == BaseInjectExpectation.EXPECTATION_TYPE.MANUAL
        && inject != null
        && PhishingContract.TYPE.equals(inject.getType());
  }

  @Override
  protected InjectExpectationResult buildDefaultPlayerResult(Double expectedScore) {
    return null;
  }

  @Override
  public ExpectationVerdict buildExpirationVerdict(
      BaseInjectExpectation leaf, Collector collector) {
    return ExpectationVerdict.fromCollector(collector, leaf.getExpectedScore());
  }
}
