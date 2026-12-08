package io.openaev.api.expectations;

import static io.openaev.database.model.BaseInjectExpectation.EXPECTATION_TYPE.LOGGING;
import static io.openaev.database.model.InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS;
import static io.openaev.utils.mapper.InjectExpectationMapper.NODE_EXPECTATION_TYPE;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.api.expectations.dto.ExpectationsDriftOutput;
import io.openaev.api.expectations.dto.ExpectationsRealignOutput;
import io.openaev.context.BulkOperationContext;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Scenario;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectRepository.ContractContent;
import io.openaev.database.repository.InjectRepository.InjectContractRef;
import io.openaev.database.repository.ScenarioRepository;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.utils.BulkDeleteChunkRunner;
import io.openaev.service.utils.BulkOperationMonitor;
import io.openaev.utils.injector_contract.InjectorContractContentUtils;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Detects and repairs "expectation drift": the divergence between the predefined expectations
 * currently exposed by an inject's injector contract (the security posture template) and the
 * expectations stored inside the inject content (inherited at creation time and deliberately kept
 * as-is afterwards, even when the contract evolves).
 *
 * <p>Drift is evaluated on the validation-defining attributes of an expectation: its type, its
 * group semantics and the security platform types expected to fulfil it. Tuning attributes (score,
 * name, description, expiration time) are deliberately ignored - users legitimately adjust those
 * per inject, and such adjustments are not a posture change.
 *
 * <p>Injects whose content carries no expectations field at all are never drifted: they inherit the
 * contract's predefined expectations dynamically at execution time (see {@link
 * InjectorContractContentUtils#setExpectations}), so they always follow the current template. An
 * explicit empty expectations array is different: the user deliberately removed every expectation,
 * which is a customization like any other - it is reported as drift (realignment being the opt-in
 * way to restore the template) but never overridden at execution time.
 *
 * <p>Realignment overwrites the drifted injects' stored expectations with the contract's current
 * predefined expectations, chunk by chunk in short independent transactions, tracked as a massive
 * operation (header progress indicator, per-entity stream events suppressed). Only the content
 * column is written: the injects are not re-saved as whole entities, so their associations (asset
 * groups, teams, tags) are never merged and a dangling association cannot fail the realignment.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ExpectationsDriftService {

  /** Small chunks keep each realign transaction - and the row locks it holds - short. */
  private static final int CHUNK_SIZE = 25;

  private static final String NODE_EXPECTATION_GROUP = "expectation_expectation_group";
  private static final String NODE_EXPECTATION_SCORE = "expectation_score";

  private final InjectRepository injectRepository;
  private final ScenarioRepository scenarioRepository;
  private final ExerciseRepository exerciseRepository;
  private final InjectorContractContentUtils injectorContractContentUtils;
  private final BulkOperationMonitor bulkOperationMonitor;
  private final BulkDeleteChunkRunner chunkRunner;
  private final ObjectMapper mapper;
  private final PreviewFeatureService previewFeatureService;

  // -- DETECTION --

  /** Computes the expectation drift report for all injects of a scenario. */
  public ExpectationsDriftOutput scenarioDrift(String scenarioId) {
    return computeDrift(
        injectRepository.findContractRefsByScenarioId(scenarioId),
        injectRepository.findContractContentsByScenarioId(scenarioId),
        resolveScenario(scenarioId).isExpectationsDriftDismissed());
  }

  /** Computes the expectation drift report for all injects of a simulation. */
  public ExpectationsDriftOutput exerciseDrift(String exerciseId) {
    return computeDrift(
        injectRepository.findContractRefsByExerciseId(exerciseId),
        injectRepository.findContractContentsByExerciseId(exerciseId),
        resolveExercise(exerciseId).isExpectationsDriftDismissed());
  }

  /** Computes the expectation drift report for a single inject (atomic testing). */
  public ExpectationsDriftOutput injectDrift(String injectId) {
    Inject inject = resolveInject(injectId);
    return computeDrift(inject, inject.isExpectationsDriftDismissed());
  }

  /**
   * Whole-scope report from a light read of the injects (content and contract id only) and of their
   * distinct contracts: loading the inject entities would pull their whole graph (status, execution
   * traces, expectations...) for nothing.
   */
  private ExpectationsDriftOutput computeDrift(
      List<InjectContractRef> injects, List<ContractContent> contracts, boolean dismissed) {
    Map<String, ContractTemplate> templates = templates(contracts);
    int total = 0;
    int drifted = 0;
    for (InjectContractRef inject : injects) {
      ContractTemplate template = templateOf(inject, templates);
      if (template == null || !template.declaresExpectations()) {
        continue;
      }
      total++;
      if (hasDrift(inject.getContent(), template)) {
        drifted++;
      }
    }
    return new ExpectationsDriftOutput(drifted > 0, drifted, total, dismissed);
  }

  private ExpectationsDriftOutput computeDrift(Inject inject, boolean dismissed) {
    ContractTemplate template = template(inject, new HashMap<>());
    if (template == null || !template.declaresExpectations()) {
      return new ExpectationsDriftOutput(false, 0, 0, dismissed);
    }
    boolean drifted = hasDrift(inject.getContent(), template);
    return new ExpectationsDriftOutput(drifted, drifted ? 1 : 0, 1, dismissed);
  }

  // -- DISMISSAL --

  /**
   * Dismisses (or restores) the drift warning of a scenario. The dismissal acknowledges that the
   * drifted expectations were customized on purpose: the UI downgrades the warning to a discreet
   * indicator. Persisted on the entity so it is shared between users; reset on realignment. Callers
   * must be transactional.
   */
  public ExpectationsDriftOutput dismissScenarioDrift(String scenarioId, boolean dismissed) {
    Scenario scenario = resolveScenario(scenarioId);
    scenario.setExpectationsDriftDismissed(dismissed);
    scenarioRepository.save(scenario);
    return computeDrift(
        injectRepository.findContractRefsByScenarioId(scenarioId),
        injectRepository.findContractContentsByScenarioId(scenarioId),
        dismissed);
  }

  /** Dismisses (or restores) the drift warning of a simulation. Callers must be transactional. */
  public ExpectationsDriftOutput dismissExerciseDrift(String exerciseId, boolean dismissed) {
    Exercise exercise = resolveExercise(exerciseId);
    exercise.setExpectationsDriftDismissed(dismissed);
    exerciseRepository.save(exercise);
    return computeDrift(
        injectRepository.findContractRefsByExerciseId(exerciseId),
        injectRepository.findContractContentsByExerciseId(exerciseId),
        dismissed);
  }

  /**
   * Dismisses (or restores) the drift warning of an atomic testing. Callers must be transactional.
   */
  public ExpectationsDriftOutput dismissInjectDrift(String injectId, boolean dismissed) {
    Inject inject = resolveInject(injectId);
    inject.setExpectationsDriftDismissed(dismissed);
    injectRepository.save(inject);
    return computeDrift(inject, dismissed);
  }

  /**
   * Whether the stored expectations of the inject diverge from the predefined expectations
   * currently exposed by its injector contract.
   */
  public boolean hasDrift(Inject inject) {
    return hasDrift(inject, new HashMap<>());
  }

  /**
   * Cached variant for whole-scope walks: injects of a scenario or simulation massively share
   * contracts, and the contract template only depends on the contract, so re-parsing the contract
   * content per inject would be pure redundant work. The cache is scoped to one request: contract
   * content cannot change mid-walk.
   */
  private boolean hasDrift(Inject inject, Map<String, ContractTemplate> templateCache) {
    return isDrifted(inject.getContent(), template(inject, templateCache));
  }

  private boolean isDrifted(ObjectNode injectContent, ContractTemplate template) {
    return template != null && template.declaresExpectations() && hasDrift(injectContent, template);
  }

  private boolean hasDrift(ObjectNode injectContent, ContractTemplate template) {
    List<String> injectSignatures = injectExpectationSignatures(injectContent, template);
    if (injectSignatures == null) {
      // No stored expectations field: the inject inherits the contract's predefined expectations
      // dynamically at execution time, so it always follows the current template.
      return false;
    }
    return !template.signatures().equals(injectSignatures);
  }

  /**
   * The template of each contract of a scope, by contract id. The id alone is enough: the contracts
   * are matched on the tenant of the injects, and the injects of a scope share one tenant.
   */
  private Map<String, ContractTemplate> templates(List<ContractContent> contracts) {
    Map<String, ContractTemplate> templates = new HashMap<>();
    LoggingFeature loggingFeature = new LoggingFeature();
    for (ContractContent contract : contracts) {
      templates.put(contract.getId(), template(contract.getContent(), loggingFeature));
    }
    return templates;
  }

  private static ContractTemplate templateOf(
      InjectContractRef inject, Map<String, ContractTemplate> templates) {
    return inject.getContractId() == null ? null : templates.get(inject.getContractId());
  }

  /** The template of the inject's contract, null when the inject has no contract. */
  private ContractTemplate template(Inject inject, Map<String, ContractTemplate> templateCache) {
    return inject
        .getInjectorContract()
        .map(
            contract ->
                templateCache.computeIfAbsent(
                    contract.getId(), id -> template(contract.getContent(), new LoggingFeature())))
        .orElse(null);
  }

  private ContractTemplate template(String rawContent, LoggingFeature loggingFeature) {
    JsonNode content = injectorContractContentUtils.readContent(rawContent);
    return new ContractTemplate(
        content,
        injectorContractContentUtils
            .fields(content)
            .containsKey(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS),
        loggingFeature);
  }

  /**
   * The LOGGING_EXPECTATION preview feature, read at most once per walk and only when a Logging
   * expectation shows up: most contracts and injects carry none.
   */
  private final class LoggingFeature {
    private Boolean enabled;

    boolean enabled() {
      if (enabled == null) {
        enabled = previewFeatureService.isFeatureEnabled(PreviewFeature.LOGGING_EXPECTATION);
      }
      return enabled;
    }
  }

  /**
   * A contract's content parsed once per walk. Its signatures are derived on first use only: most
   * injects carry no stored expectations, and then the contract side is never compared.
   */
  private final class ContractTemplate {
    private final JsonNode content;
    private final boolean declaresExpectations;
    private final LoggingFeature loggingFeature;
    private List<String> signatures;

    private ContractTemplate(
        JsonNode content, boolean declaresExpectations, LoggingFeature loggingFeature) {
      this.content = content;
      this.declaresExpectations = declaresExpectations;
      this.loggingFeature = loggingFeature;
    }

    boolean declaresExpectations() {
      return declaresExpectations;
    }

    List<JsonNode> predefinedExpectations() {
      return injectorContractContentUtils.getPredefinedExpectationNodes(content).stream()
          .filter(this::counts)
          .toList();
    }

    /**
     * Whether an expectation takes part in the drift. A Logging expectation counts only while its
     * preview feature is on: otherwise new injects do not get it and execution does not create it.
     */
    boolean counts(JsonNode expectation) {
      return !LOGGING.name().equals(expectation.path(NODE_EXPECTATION_TYPE).asText())
          || loggingFeature.enabled();
    }

    List<String> signatures() {
      if (signatures == null) {
        signatures =
            predefinedExpectations().stream()
                .map(ExpectationsDriftService.this::signature)
                .sorted()
                .toList();
      }
      return signatures;
    }
  }

  /**
   * Canonical signatures of the expectations stored in the inject content, or {@code null} when the
   * content carries no expectations field (the inject then follows the contract dynamically). An
   * explicit empty array yields an empty signature list: the user deliberately removed every
   * expectation, which counts as drift against a contract that declares predefined ones.
   */
  private List<String> injectExpectationSignatures(ObjectNode content, ContractTemplate template) {
    if (content == null) {
      return null;
    }
    JsonNode expectations = content.get(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS);
    if (expectations == null || expectations.isNull() || !expectations.isArray()) {
      return null;
    }
    List<String> signatures = new ArrayList<>();
    for (JsonNode expectation : expectations) {
      if (template.counts(expectation)) {
        signatures.add(signature(expectation));
      }
    }
    Collections.sort(signatures);
    return signatures;
  }

  /**
   * Canonical, order-insensitive signature of the validation-defining attributes of an expectation:
   * type, group semantics and expected security platform types. Tuning attributes (score, name,
   * description, expiration time) are excluded on purpose.
   */
  private String signature(JsonNode expectation) {
    String type = expectation.path(NODE_EXPECTATION_TYPE).asText("");
    boolean group = expectation.path(NODE_EXPECTATION_GROUP).asBoolean(false);
    List<String> platforms = new ArrayList<>();
    JsonNode platformsNode =
        expectation.get(InjectorContractContentUtils.NODE_EXPECTED_SECURITY_PLATFORM_TYPES);
    if (platformsNode != null && platformsNode.isArray()) {
      platformsNode.forEach(platform -> platforms.add(platform.asText()));
    }
    Collections.sort(platforms);
    return type + "|" + group + "|" + String.join(",", platforms);
  }

  // -- REALIGNMENT --

  /** A drifted inject and its content realigned onto its contract's template. */
  private record Realignment(String injectId, ObjectNode content) {}

  /** Realigns all drifted injects of a scenario onto their contract templates. */
  public ExpectationsRealignOutput realignScenario(TxCtx ctx, String scenarioId) {
    ExpectationsRealignOutput output =
        realign(
            ctx,
            chunkRunner.call(
                ctx,
                () ->
                    realignments(
                        injectRepository.findContractRefsByScenarioId(scenarioId),
                        injectRepository.findContractContentsByScenarioId(scenarioId))));
    // Realignment closes the drift episode: a future drift is a new event and must surface the
    // full warning again, not inherit a stale dismissal.
    chunkRunner.call(
        ctx,
        () -> {
          Scenario scenario = resolveScenario(scenarioId);
          scenario.setExpectationsDriftDismissed(false);
          return scenarioRepository.save(scenario);
        });
    return output;
  }

  /** Realigns all drifted injects of a simulation onto their contract templates. */
  public ExpectationsRealignOutput realignExercise(TxCtx ctx, String exerciseId) {
    ExpectationsRealignOutput output =
        realign(
            ctx,
            chunkRunner.call(
                ctx,
                () ->
                    realignments(
                        injectRepository.findContractRefsByExerciseId(exerciseId),
                        injectRepository.findContractContentsByExerciseId(exerciseId))));
    chunkRunner.call(
        ctx,
        () -> {
          Exercise exercise = resolveExercise(exerciseId);
          exercise.setExpectationsDriftDismissed(false);
          return exerciseRepository.save(exercise);
        });
    return output;
  }

  /** Realigns a single inject (atomic testing) onto its contract template. */
  public ExpectationsRealignOutput realignInject(TxCtx ctx, String injectId) {
    Inject inject = chunkRunner.call(ctx, () -> resolveInject(injectId));
    ContractTemplate template = template(inject, new HashMap<>());
    List<Realignment> realignments =
        isDrifted(inject.getContent(), template)
            ? List.of(
                new Realignment(inject.getId(), realignedContent(inject.getContent(), template)))
            : List.of();
    ExpectationsRealignOutput output = realign(ctx, realignments);
    chunkRunner.call(
        ctx,
        () -> {
          Inject realigned = resolveInject(injectId);
          // The content was written by a query, which the inject entity of this session does not
          // see: without it, the save below would write the old content back.
          realignments.forEach(
              realignment -> {
                realigned.setContent(realignment.content());
                realigned.setUpdatedAt(Instant.now());
              });
          realigned.setExpectationsDriftDismissed(false);
          return injectRepository.save(realigned);
        });
    return output;
  }

  /** The drifted injects of a scope and their realigned content, without loading the injects. */
  private List<Realignment> realignments(
      List<InjectContractRef> injects, List<ContractContent> contracts) {
    Map<String, ContractTemplate> templates = templates(contracts);
    List<Realignment> realignments = new ArrayList<>();
    for (InjectContractRef inject : injects) {
      ContractTemplate template = templateOf(inject, templates);
      if (isDrifted(inject.getContent(), template)) {
        realignments.add(
            new Realignment(inject.getId(), realignedContent(inject.getContent(), template)));
      }
    }
    return realignments;
  }

  /**
   * Overwrites the stored expectations of every drifted inject with the predefined expectations of
   * its injector contract. Callers must NOT be transactional: each chunk commits in its own short
   * transaction (through {@link BulkDeleteChunkRunner}), while the whole operation is tracked as a
   * massive operation with aggregated progress events.
   */
  private ExpectationsRealignOutput realign(TxCtx ctx, List<Realignment> drifted) {
    if (drifted.isEmpty()) {
      return new ExpectationsRealignOutput(0);
    }
    String operationId =
        bulkOperationMonitor.start(ctx, "realign", "inject expectations", drifted.size());
    try {
      for (int start = 0; start < drifted.size(); start += CHUNK_SIZE) {
        List<Realignment> chunk =
            drifted.subList(start, Math.min(start + CHUNK_SIZE, drifted.size()));
        // The suppression scope wraps the transaction proxy call (not just the work): lifecycle
        // events also fire during the commit-time flush, inside chunkRunner.call.
        BulkOperationContext.runSuppressed(
            () ->
                chunkRunner.call(
                    ctx,
                    () -> {
                      // Content-only update: a saveAll would merge the injects with their
                      // associations, and one asset group row that can no longer be loaded failed
                      // the whole realignment with a 500 (#8645).
                      chunk.forEach(
                          realignment ->
                              injectRepository.updateContent(
                                  realignment.injectId(), realignment.content(), Instant.now()));
                      return chunk.size();
                    }));
        bulkOperationMonitor.progress(operationId, chunk.size());
      }
      bulkOperationMonitor.complete(operationId);
    } catch (RuntimeException e) {
      bulkOperationMonitor.fail(operationId);
      throw e;
    }
    log.info("Realigned expectations of {} injects onto their contract templates", drifted.size());
    return new ExpectationsRealignOutput(drifted.size());
  }

  /** The inject content with its stored expectations replaced by the template's predefined ones. */
  private ObjectNode realignedContent(ObjectNode injectContent, ContractTemplate template) {
    ArrayNode expectations = mapper.createArrayNode();
    for (JsonNode predefined : template.predefinedExpectations()) {
      ObjectNode aligned = predefined.deepCopy();
      // Same normalization as InjectorContractContentUtils.setExpectations: expectations
      // inherited from the contract always start with a full score.
      aligned.put(NODE_EXPECTATION_SCORE, 100);
      expectations.add(aligned);
    }
    // A drifted inject always stores an expectations array, so its content is never null.
    // Expectations left out of the drift (Logging while its preview feature is off) stay as stored.
    for (JsonNode expectation : injectContent.get(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS)) {
      if (!template.counts(expectation)) {
        expectations.add(expectation.deepCopy());
      }
    }
    ObjectNode content = injectContent.deepCopy();
    content.set(CONTRACT_ELEMENT_CONTENT_KEY_EXPECTATIONS, expectations);
    return content;
  }

  private Inject resolveInject(String injectId) {
    return injectRepository
        .findById(injectId)
        .orElseThrow(() -> new ElementNotFoundException("Inject not found: " + injectId));
  }

  private Scenario resolveScenario(String scenarioId) {
    return scenarioRepository
        .findById(scenarioId)
        .orElseThrow(() -> new ElementNotFoundException("Scenario not found: " + scenarioId));
  }

  private Exercise resolveExercise(String exerciseId) {
    return exerciseRepository
        .findById(exerciseId)
        .orElseThrow(() -> new ElementNotFoundException("Exercise not found: " + exerciseId));
  }
}
