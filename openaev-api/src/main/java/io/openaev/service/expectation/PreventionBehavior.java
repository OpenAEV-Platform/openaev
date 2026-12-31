package io.openaev.service.expectation;

import static io.openaev.service.InjectExpectationService.COLLECTOR;
import static io.openaev.service.InjectExpectationUtils.FAILED_SCORE_VALUE;

import io.openaev.database.model.BaseInjectExpectation;
import io.openaev.database.model.InjectExpectationResult;
import io.openaev.database.model.PreventionInjectExpectation;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.TechnicalInjectExpectation;
import io.openaev.database.repository.InjectExpectationRepository;
import io.openaev.database.repository.InjectExpectationResultRepository;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.inject.service.InjectService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Behavior implementation for {@link PreventionInjectExpectation}. */
@Slf4j
@Component
public class PreventionBehavior extends AbstractTechnicalBehavior {

  /** Metadata of a result that reports a block and is still a failure: why it does not count. */
  public static final String NOT_PREVENTED_REASON = "not_prevented_reason";

  public static final String PAYLOAD_COMPLETED = "payload_completed";

  private static final Set<String> ENDPOINT_PLATFORMS =
      Set.of(
          SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name(),
          SecurityPlatform.SECURITY_PLATFORM_TYPE.XDR.name());

  public PreventionBehavior(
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
    return expectation instanceof PreventionInjectExpectation;
  }

  @Override
  public boolean supportsFormExpectationType(BaseInjectExpectation.EXPECTATION_TYPE type) {
    return type == BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION;
  }

  /** A payload that did not run in time on the target tested no prevention. */
  @Override
  protected boolean measuresPayloadExecution() {
    return true;
  }

  /**
   * {@inheritDoc} A security platform can report a block after the payload ended: nothing was
   * prevented on an agent whose main command completed, so the answer becomes a failure that
   * carries the reason. Without a clear execution result the block is kept, not to lose a real one.
   * Only the collectors of an endpoint security platform are read: a network block can leave the
   * command with exit code 0. An answer entered by a user is kept.
   */
  @Override
  public List<? extends BaseInjectExpectation> withdrawContradictedSuccesses(
      List<? extends BaseInjectExpectation> expectations) {
    List<BaseInjectExpectation> withdrawn = new ArrayList<>();
    for (BaseInjectExpectation leaf : expectations) {
      List<InjectExpectationResult> blocks = endpointBlocks(leaf);
      if (blocks.isEmpty()) {
        continue;
      }
      MainCommandOutcome outcome = TargetExecutionProof.mainCommandOutcome(leaf);
      if (outcome == MainCommandOutcome.COMPLETED) {
        blocks.forEach(block -> withdraw(block, leaf));
        leaf.setScore(computeLeafScore(leaf));
        withdrawn.add(leaf);
      } else if (outcome == MainCommandOutcome.UNKNOWN) {
        log.info(
            "Prevention kept on expectation {}: no execution result tells whether the payload was"
                + " stopped",
            leaf.getId());
      }
    }
    return withdrawn;
  }

  /** Whether the source reported a block that does not count: the payload ran to completion. */
  public static boolean isWithdrawn(InjectExpectationResult result) {
    return result.getMetadata() != null
        && PAYLOAD_COMPLETED.equals(result.getMetadata().get(NOT_PREVENTED_REASON));
  }

  private static List<InjectExpectationResult> endpointBlocks(BaseInjectExpectation leaf) {
    if (leaf.getResults() == null) {
      return List.of();
    }
    return leaf.getResults().stream()
        .filter(r -> COLLECTOR.equals(r.getSourceType()))
        .filter(
            r ->
                r.getSourcePlatform() != null && ENDPOINT_PLATFORMS.contains(r.getSourcePlatform()))
        .filter(r -> r.getScore() != null && r.getScore() >= leaf.getExpectedScore())
        .toList();
  }

  private void withdraw(InjectExpectationResult block, BaseInjectExpectation leaf) {
    block.setScore(FAILED_SCORE_VALUE);
    block.setResult(resolveResultLabel(leaf, FAILED_SCORE_VALUE));
    Map<String, String> metadata =
        block.getMetadata() == null ? new HashMap<>() : new HashMap<>(block.getMetadata());
    metadata.put(NOT_PREVENTED_REASON, PAYLOAD_COMPLETED);
    block.setMetadata(metadata);
  }

  @Override
  protected TechnicalInjectExpectation newTechnicalExpectation() {
    return new PreventionInjectExpectation();
  }
}
