package io.openaev.service.expectation;

import io.openaev.database.model.AgentHijackingInjectExpectation;
import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectExpectationResult;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectExpectationResultRepository;
import io.openaev.model.inject.form.Expectation;
import io.openaev.service.InjectExpectationUtils;
import org.springframework.stereotype.Component;

/**
 * Behavior implementation for {@link AgentHijackingInjectExpectation}: a player-level expectation
 * answered by a collector reading the traces of the AI agent behind the player, not by the player.
 */
@Component
public class AgentHijackingBehavior extends AbstractTableTopBehavior {

  public AgentHijackingBehavior(
      InjectExpectationRepository injectExpectationRepository,
      InjectExpectationResultRepository injectExpectationResultRepository) {
    super(injectExpectationRepository, injectExpectationResultRepository);
  }

  @Override
  public boolean supports(BaseInjectExpectation expectation) {
    return expectation instanceof AgentHijackingInjectExpectation;
  }

  @Override
  public boolean supportsFormExpectationType(BaseInjectExpectation.EXPECTATION_TYPE type) {
    return type == BaseInjectExpectation.EXPECTATION_TYPE.AGENT_HIJACKING;
  }

  /** No default result: the player stays pending until the collector or the expiration answers. */
  @Override
  protected InjectExpectationResult buildDefaultPlayerResult(Double expectedScore) {
    return null;
  }

  @Override
  public AgentHijackingInjectExpectation convertFormExpectationToBaseInjectExpectation(
      Expectation formExpectation, Exercise exercise, Inject inject) {
    AgentHijackingInjectExpectation expectation = new AgentHijackingInjectExpectation();
    InjectExpectationUtils.setCommonFields(
        expectation, formExpectation, exercise, inject, this.expectationPropertiesConfig);
    return expectation;
  }
}
