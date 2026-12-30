package io.openaev.service.attackpath;

import static io.openaev.service.attackpath.AttackPathGraphService.CATEGORY_CREDENTIALS;
import static io.openaev.service.attackpath.AttackPathGraphService.GREEN;
import static io.openaev.service.attackpath.AttackPathGraphService.ORANGE;
import static io.openaev.service.attackpath.AttackPathGraphService.YELLOW;

import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.context.MarkingCtx;
import io.openaev.context.TxCtx;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.attackpath.projection.AttackPathEndpointTypeCountRow;
import io.openaev.database.model.attackpath.projection.AttackPathExecutionRow;
import io.openaev.database.model.attackpath.projection.AttackPathFindingRow;
import io.openaev.database.repository.InjectStatusRepository.AgentEndDate;
import io.openaev.database.repository.InjectStatusRepository.InjectTraceMessage;
import io.openaev.database.repository.attackpath.AttackPathExecutionRepository;
import io.openaev.database.repository.attackpath.AttackPathExecutionRepository.ExecutionText;
import io.openaev.database.repository.attackpath.AttackPathFindingRepository;
import io.openaev.rest.exercise.service.ExerciseService;
import io.openaev.rest.inject.service.InjectStatusService;
import io.openaev.service.UserService;
import io.openaev.service.attackpath.AttackPathGraphService.AssetLabel;
import io.openaev.service.attackpath.dto.AttackPathResultRow;
import io.openaev.service.attackpath.dto.AttackPathResultsExport;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.utils.TxCtxScopeUtils;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The results export of a simulation: one row per execution of its Attack Path, in the order they
 * ran, with what the user sees there. The reads are the Attack Path ones, so the tenant and marking
 * filters of the statement inspector apply to the file as they do to the screen.
 */
@Service
@RequiredArgsConstructor
public class AttackPathResultsExportService {

  public static final int TERMINAL_OUTPUT_MAX_LENGTH = 20_000;
  public static final String TRUNCATION_MARKER = "\n[Output truncated after 20,000 characters]";
  public static final String RESULT_ERROR = "Error";
  private static final String CLEARANCE_ALL = "unrestricted";
  private static final String CLEARANCE_NONE = "none";

  private static final DateTimeFormatter FILE_TIMESTAMP =
      DateTimeFormatter.ofPattern("yyyyMMddHHmm").withZone(ZoneOffset.UTC);

  private final AttackPathExecutionRepository executionRepository;
  private final AttackPathFindingRepository findingRepository;
  private final AttackPathGraphService graphService;
  private final InjectStatusService injectStatusService;
  private final ExerciseService exerciseService;
  private final UserService userService;
  private final MarkingClearanceCacheManager clearanceCacheManager;
  private final MarkingDefinitionService markingDefinitionService;

  /**
   * The rows are read lazily from the caller's transaction, which must exist: the command and
   * output of each execution are streamed, never all held at once.
   */
  @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
  public AttackPathResultsExport export(TxCtx ctx, String simulationId) {
    Map<String, AttackPathExecutionRow> executions =
        executionRepository.findGraphRows(simulationId).stream()
            .collect(Collectors.toMap(AttackPathExecutionRow::id, Function.identity()));
    Simulation simulation = simulation(ctx, simulationId, executions.values());
    String fileName = fileName(simulation.name(), clearance(simulation.tenantId()), Instant.now());
    return new AttackPathResultsExport(fileName, rows(simulationId, executions));
  }

  // -- ROWS --

  /** What every row needs beyond its own execution, read once for the whole simulation. */
  private record Lookups(
      Map<String, Set<String>> secretsByEndpoint,
      Map<String, Long> findingCountByExecution,
      Map<String, String> injectIdByStepId,
      Map<String, ExecutionStatus> statusByInjectId,
      Map<String, Instant> endDateByInjectId,
      Map<String, Map<String, Instant>> agentEndDatesByInjectId,
      Map<String, List<InjectTraceMessage>> errorTracesByInjectId,
      Map<String, String> commandLineByInjectId,
      Map<String, String> remediationByStepId,
      Map<String, AssetLabel> assetsById,
      Map<String, Long> chokepointByEndpoint,
      Map<String, String> contractNames) {}

  private Stream<AttackPathResultRow> rows(
      String simulationId, Map<String, AttackPathExecutionRow> executions) {
    if (executions.isEmpty()) {
      return Stream.empty();
    }
    Lookups lookups = lookups(simulationId, executions.values());
    AtomicInteger stepOrder = new AtomicInteger();
    // Past the limit, read as far as the longest secret: one crossing the cut is then seen whole.
    int outputLength = TERMINAL_OUTPUT_MAX_LENGTH + 1 + longestSecret(lookups.secretsByEndpoint());
    // A run written between the two reads is left out: it has no lookups.
    return executionRepository
        .streamTextsBySimulationId(simulationId, outputLength)
        .filter(text -> executions.containsKey(text.getId()))
        .map(text -> row(stepOrder.incrementAndGet(), executions.get(text.getId()), text, lookups));
  }

  private Lookups lookups(String simulationId, Collection<AttackPathExecutionRow> executions) {
    List<AttackPathFindingRow> findings = findingRepository.findGraphRows(simulationId);
    Set<String> stepIds = collect(executions, AttackPathExecutionRow::stepId);
    Map<String, String> injectIdByStepId =
        stepIds.isEmpty() ? Map.of() : graphService.injectIdsByStepIds(stepIds);
    Set<String> injectIds = new HashSet<>(injectIdByStepId.values());
    // Only a network injector, which runs no payload, needs its command line rebuilt.
    Set<String> networkInjectIds =
        executions.stream()
            .filter(e -> e.payloadId() == null && e.stepId() != null)
            .map(e -> injectIdByStepId.get(e.stepId()))
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    Set<String> assetIds = collect(executions, AttackPathExecutionRow::targetAssetId);
    // The score reads the criticality by endpoint key, as the graph does.
    assetIds.addAll(collect(executions, AttackPathExecutionRow::targetKey));
    Map<String, AssetLabel> assetsById = graphService.assetLabels(assetIds);
    return new Lookups(
        secretsByEndpoint(findings),
        findingCountByExecution(findings),
        injectIdByStepId,
        graphService.visibleStatusesByInjectIds(injectIds),
        injectStatusService.findEndDatesByInjectIds(injectIds),
        agentEndDatesByInjectId(injectIds),
        injectStatusService.findErrorTracesByInjectIds(injectIds).stream()
            .collect(Collectors.groupingBy(InjectTraceMessage::getInjectId)),
        graphService.injectorCommandLines(
            graphService.injectIdsShowingGlobalTraces(networkInjectIds)),
        graphService.remediationNotesByStepIds(stepIds),
        assetsById,
        chokepointByEndpoint(simulationId, assetsById),
        graphService.resolveContractNames(
            collect(executions, AttackPathExecutionRow::contractExternalId),
            executions.iterator().next().tenantId()));
  }

  private AttackPathResultRow row(
      int stepOrder, AttackPathExecutionRow e, ExecutionText text, Lookups lookups) {
    String injectId = e.stepId() == null ? null : lookups.injectIdByStepId().get(e.stepId());
    Set<String> secrets = lookups.secretsByEndpoint().getOrDefault(e.targetKey(), Set.of());
    AssetLabel asset =
        e.targetAssetId() == null ? null : lookups.assetsById().get(e.targetAssetId());
    Instant end = endDate(lookups, injectId, e.agentId());
    String command =
        (text.getCommand() == null || text.getCommand().isBlank()) && injectId != null
            ? lookups.commandLineByInjectId().get(injectId)
            : text.getCommand();
    return new AttackPathResultRow(
        stepOrder,
        targetedAsset(e, asset),
        // No value reads as Unknown, as on the chokepoint card.
        asset == null || asset.criticality() == null
            ? AssetCriticality.UNKNOWN.name()
            : asset.criticality(),
        lookups.chokepointByEndpoint().getOrDefault(e.targetKey(), 0L),
        e.payloadId() != null ? e.payloadId() : e.contractExternalId(),
        e.payloadName() != null || e.contractExternalId() == null
            ? e.payloadName()
            : lookups.contractNames().get(e.contractExternalId()),
        AttackPathGraphService.maskSecrets(command, secrets),
        result(injectId == null ? null : lookups.statusByInjectId().get(injectId), e),
        lookups.findingCountByExecution().getOrDefault(e.id(), 0L).intValue(),
        terminalOutput(text.getTerminalOutput(), secrets),
        AttackPathGraphService.maskSecrets(
            injectId == null
                ? null
                : errorMessage(lookups.errorTracesByInjectId().get(injectId), e),
            secrets),
        agentExecutor(e),
        e.stepId() == null ? null : lookups.remediationByStepId().get(e.stepId()),
        e.executedAt() == null ? null : e.executedAt().toString(),
        end == null ? null : end.toString(),
        durationMs(e.executedAt(), end));
  }

  /** The score of each endpoint with a finding, counted as the graph counts it. */
  private Map<String, Long> chokepointByEndpoint(
      String simulationId, Map<String, AssetLabel> assetsById) {
    Map<String, Long> findingsByEndpoint =
        findingRepository.findEndpointTypeCounts(simulationId).stream()
            .filter(count -> count.endpointKey() != null)
            .collect(
                Collectors.groupingBy(
                    AttackPathEndpointTypeCountRow::endpointKey,
                    Collectors.summingLong(AttackPathEndpointTypeCountRow::distinctValues)));
    findingsByEndpoint.replaceAll(
        (endpointKey, findings) -> {
          AssetLabel asset = assetsById.get(endpointKey);
          return AttackPathGraphService.chokepointScore(
              findings, asset == null ? null : asset.criticality());
        });
    return findingsByEndpoint;
  }

  /** The secret of every credential found on each endpoint, to mask it in free text. */
  private static Map<String, Set<String>> secretsByEndpoint(List<AttackPathFindingRow> findings) {
    Map<String, Set<String>> secrets = new HashMap<>();
    for (AttackPathFindingRow f : findings) {
      if (!CATEGORY_CREDENTIALS.equals(f.type()) || f.endpointKey() == null) {
        continue;
      }
      String secret = AttackPathGraphService.credentialSecret(f.value());
      if (secret != null && !secret.isEmpty()) {
        secrets.computeIfAbsent(f.endpointKey(), k -> new HashSet<>()).add(secret);
      }
    }
    return secrets;
  }

  /** The number of findings each execution produced; an output that is not a finding is not one. */
  private static Map<String, Long> findingCountByExecution(List<AttackPathFindingRow> findings) {
    return findings.stream()
        .filter(f -> f.isFinding() && f.executionId() != null)
        .collect(
            Collectors.groupingBy(
                AttackPathFindingRow::executionId,
                Collectors.mapping(
                    AttackPathFindingRow::id,
                    Collectors.collectingAndThen(Collectors.toSet(), set -> (long) set.size()))));
  }

  private static <T> Set<String> collect(Collection<T> rows, Function<T, String> field) {
    return rows.stream().map(field).filter(Objects::nonNull).collect(Collectors.toSet());
  }

  /**
   * The same label as the execution drawer: the asset's name, else the first value the execution
   * recorded of its target. A discovered target records its hostname and IP as empty strings.
   */
  private static String targetedAsset(AttackPathExecutionRow e, AssetLabel asset) {
    return Stream.of(
            asset == null ? null : asset.name(),
            e.targetHostname(),
            e.targetIp(),
            e.targetKey(),
            e.targetRawValue())
        .filter(value -> value != null && !value.isBlank())
        .findFirst()
        .orElse(null);
  }

  /** When each agent of the injects completed, by inject then agent. */
  private Map<String, Map<String, Instant>> agentEndDatesByInjectId(Set<String> injectIds) {
    Map<String, Map<String, Instant>> endDates = new HashMap<>();
    for (AgentEndDate end : injectStatusService.findAgentEndDatesByInjectIds(injectIds)) {
      endDates
          .computeIfAbsent(end.getInjectId(), k -> new HashMap<>())
          .put(end.getAgentId(), end.getEndDate());
    }
    return endDates;
  }

  /**
   * An agent's run ends when that agent completed; a run with no agent, or whose agent never
   * completed, when its inject did.
   */
  private static Instant endDate(Lookups lookups, String injectId, String agentId) {
    if (injectId == null) {
      return null;
    }
    Instant agentEnd =
        agentId == null
            ? null
            : lookups.agentEndDatesByInjectId().getOrDefault(injectId, Map.of()).get(agentId);
    return agentEnd != null ? agentEnd : lookups.endDateByInjectId().get(injectId);
  }

  /**
   * "Error" when the inject failed, otherwise the verdict the Attack Path shows for the execution,
   * with the same labels as its legend.
   */
  private static String result(ExecutionStatus status, AttackPathExecutionRow e) {
    if (status == ExecutionStatus.ERROR) {
      return RESULT_ERROR;
    }
    return switch (AttackPathGraphService.severity(
        e.preventionStatus(), e.detectionStatus(), e.loggingStatus())) {
      case GREEN -> "Prevented";
      case ORANGE -> "Detected, not prevented";
      case YELLOW -> "Logged only";
      default -> "Not prevented, detected or logged";
    };
  }

  /**
   * The messages of the inject's error traces about this run: those of its agent, those an injector
   * scoped to its asset, and the global ones.
   */
  private static String errorMessage(
      List<InjectTraceMessage> errorTraces, AttackPathExecutionRow e) {
    if (errorTraces == null) {
      return null;
    }
    String message =
        errorTraces.stream()
            .filter(t -> isAbout(t, e))
            .map(InjectTraceMessage::getMessage)
            .filter(Objects::nonNull)
            .distinct()
            .collect(Collectors.joining("\n"));
    return message.isEmpty() ? null : message;
  }

  private static boolean isAbout(InjectTraceMessage trace, AttackPathExecutionRow e) {
    if (trace.getAgentId() != null) {
      return trace.getAgentId().equals(e.agentId());
    }
    String[] assetIds = trace.getIdentifiers();
    return assetIds == null
        || assetIds.length == 0
        || Arrays.asList(assetIds).contains(e.targetAssetId());
  }

  private static String agentExecutor(AttackPathExecutionRow e) {
    if (e.agentName() == null) {
      return e.sourceInjector();
    }
    return e.agentPrivilege() == null
        ? e.agentName()
        : e.agentName() + " (" + e.agentPrivilege() + ")";
  }

  private static int longestSecret(Map<String, Set<String>> secretsByEndpoint) {
    return secretsByEndpoint.values().stream()
        .flatMap(Set::stream)
        .mapToInt(String::length)
        .max()
        .orElse(0);
  }

  /**
   * The output masked, cut at the limit before masking: a mask shorter than its secret would
   * otherwise pull text from past the limit into the file. The cut moves back before any secret it
   * would split, so no part of a secret is written in clear.
   */
  private static String terminalOutput(String output, Set<String> secrets) {
    if (output == null || output.length() <= TERMINAL_OUTPUT_MAX_LENGTH) {
      return AttackPathGraphService.maskSecrets(output, secrets);
    }
    int cut = TERMINAL_OUTPUT_MAX_LENGTH;
    boolean moved = true;
    while (moved) {
      moved = false;
      for (String secret : secrets) {
        int start = output.indexOf(secret, Math.max(0, cut - secret.length() + 1));
        if (start >= 0 && start < cut) {
          cut = start;
          moved = true;
        }
      }
    }
    return AttackPathGraphService.maskSecrets(output.substring(0, cut), secrets)
        + TRUNCATION_MARKER;
  }

  private static Long durationMs(Instant start, Instant end) {
    if (start == null || end == null || end.isBefore(start)) {
      return null;
    }
    return Duration.between(start, end).toMillis();
  }

  // -- FILE NAME --

  private record Simulation(String name, String tenantId) {}

  /**
   * A seed simulation is not a real exercise: it is named by its id, in the tenant of the rows the
   * reader sees, as the other Attack Path reads take it.
   */
  private Simulation simulation(
      TxCtx ctx, String simulationId, Collection<AttackPathExecutionRow> executions) {
    if (AttackPathIds.isSeedId(simulationId)) {
      String tenantId =
          executions.stream()
              .findFirst()
              .map(AttackPathExecutionRow::tenantId)
              .orElseGet(() -> TxCtxScopeUtils.requireOneTenantOfScope(ctx));
      return new Simulation(simulationId, tenantId);
    }
    Exercise exercise = exerciseService.exercise(ctx, simulationId);
    return new Simulation(exercise.getName(), exercise.getTenant().getId());
  }

  /**
   * The user's clearance in the simulation's tenant, as the highest marking held of each type (e.g.
   * {@code TLP:AMBER}), so two exports of the same simulation by users of different clearances are
   * told apart.
   */
  private String clearance(String tenantId) {
    MarkingCtx clearance =
        clearanceCacheManager.findClearance(userService.currentUser().getId(), tenantId);
    return switch (clearance) {
      case MarkingCtx.All all -> CLEARANCE_ALL;
      case MarkingCtx.None none -> CLEARANCE_NONE;
      case MarkingCtx.Restricted restricted ->
          highestPerType(markingDefinitionService.findAllByIds(restricted.markingIds(), tenantId));
    };
  }

  private static String highestPerType(List<MarkingDefinition> definitions) {
    Map<String, MarkingDefinition> highest = new LinkedHashMap<>();
    definitions.stream()
        .sorted(Comparator.comparing(MarkingDefinition::getType))
        .forEach(d -> highest.merge(d.getType(), d, (a, b) -> b.getOrder() > a.getOrder() ? b : a));
    String names =
        highest.values().stream()
            .map(MarkingDefinition::getDefinition)
            .collect(Collectors.joining("-"));
    return names.isEmpty() ? CLEARANCE_NONE : names;
  }

  /** {@code <simulation>_results_<yyyyMMddHHmm UTC>_<clearance>.csv}, safe for any file system. */
  private static String fileName(String simulationName, String clearance, Instant now) {
    return safe(simulationName)
        + "_results_"
        + FILE_TIMESTAMP.format(now)
        + "_"
        + safe(clearance)
        + ".csv";
  }

  private static String safe(String part) {
    return part.replaceAll("[^A-Za-z0-9._-]", "_");
  }
}
