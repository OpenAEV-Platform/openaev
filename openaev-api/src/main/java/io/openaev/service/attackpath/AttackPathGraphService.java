package io.openaev.service.attackpath;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.AssetCriticality;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.PrimitiveType;
import io.openaev.database.model.attackpath.AttackPathExecution;
import io.openaev.database.model.attackpath.AttackPathExecutionRemediation;
import io.openaev.database.model.attackpath.projection.AttackPathEdgeGroupRow;
import io.openaev.database.model.attackpath.projection.AttackPathEndpointFindingRow;
import io.openaev.database.model.attackpath.projection.AttackPathEndpointFindingVerdictRow;
import io.openaev.database.model.attackpath.projection.AttackPathEndpointGroupRow;
import io.openaev.database.model.attackpath.projection.AttackPathEndpointTypeCountRow;
import io.openaev.database.model.attackpath.projection.AttackPathExecutionRow;
import io.openaev.database.model.attackpath.projection.AttackPathFindingExecutionRow;
import io.openaev.database.model.attackpath.projection.AttackPathFindingListRow;
import io.openaev.database.model.attackpath.projection.AttackPathFindingRow;
import io.openaev.database.model.attackpath.projection.AttackPathInjectorMetaRow;
import io.openaev.database.model.attackpath.projection.AttackPathSimSummaryRow;
import io.openaev.database.model.attackpath.projection.AttackPathTypeCountRow;
import io.openaev.database.repository.AssetRepository;
import io.openaev.database.repository.ConditionRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectStatusRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.database.repository.StepConditionRow;
import io.openaev.database.repository.StepRepository;
import io.openaev.database.repository.attackpath.AttackPathExecutionRemediationRepository;
import io.openaev.database.repository.attackpath.AttackPathExecutionRepository;
import io.openaev.database.repository.attackpath.AttackPathFindingRepository;
import io.openaev.expectation.ExpectationType;
import io.openaev.rest.payload.form.DetectionRemediationOutput;
import io.openaev.service.InjectVisibleStatusService;
import io.openaev.service.InjectVisibleStatusService.StoredStatus;
import io.openaev.service.attackpath.dto.AttackPathAttackPatternDTO;
import io.openaev.service.attackpath.dto.AttackPathCounters;
import io.openaev.service.attackpath.dto.AttackPathDTO;
import io.openaev.service.attackpath.dto.AttackPathEdges;
import io.openaev.service.attackpath.dto.AttackPathEndpointRelationsDTO;
import io.openaev.service.attackpath.dto.AttackPathExecutionDetailDTO;
import io.openaev.service.attackpath.dto.AttackPathExecutionFindingItemDTO;
import io.openaev.service.attackpath.dto.AttackPathExpandDTO;
import io.openaev.service.attackpath.dto.AttackPathFindingItemDTO;
import io.openaev.service.attackpath.dto.AttackPathFindingPageDTO;
import io.openaev.service.attackpath.dto.AttackPathFindingVerdictsDTO;
import io.openaev.service.attackpath.dto.AttackPathNodeDTO;
import io.openaev.service.attackpath.dto.ConsumedFindingKeyDTO;
import io.openaev.utils.SensitiveValueMaskingUtils;
import io.openaev.utils.mapper.PayloadMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rebuilds a simulation's attack-path graph (issue 6647). The graph comes from two flat, indexed
 * reads (Read A: executions; Read B: findings joined to their producing execution) plus one
 * in-memory pass that turns the rows into {@code {nodes, edges, counters}} with the deterministic
 * IDs from {@link AttackPathIds}. Full mode adds one more batched read for the kill-chain fields
 * (the executions' step-template conditions, resolved once per distinct step template), skipped
 * when no execution carries a step template. No recursion, and the number of SQL statements is
 * constant (three in full mode, two otherwise), independent of the graph size. Each read is walked
 * exactly once (counters are accumulated inside the findings pass).
 *
 * <p>The execution is carried on the source-to-target edge (its {@code executionIds}), not as a
 * standalone map node (design O2), while the left feed still lists every execution.
 */
@Service
@RequiredArgsConstructor
public class AttackPathGraphService {

  private static final String SOURCE_INJECTOR = "INJECTOR";
  private static final String PREVENTED = ExpectationType.PREVENTION.successLabel;
  private static final String DETECTED = ExpectationType.DETECTION.successLabel;
  private static final String LOGGED = ExpectationType.LOGGING.successLabel;

  private static final String TYPE_INJECTOR = "INJECTOR";
  // The command is the first global trace of an injector, or the second after its boilerplate.
  private static final int COMMAND_TRACE_CANDIDATES = 2;
  private static final String TYPE_ASSET = "ASSET";
  private static final String TYPE_EXECUTION = "EXECUTION";
  private static final String TYPE_FINDING_TYPE = "FINDING_TYPE";
  private static final String TYPE_FINDING = "FINDING";

  private static final String EDGE_EXECUTIONS = "EDGE_EXECUTIONS";
  private static final String EDGE_ENDPOINT_FINDINGS_TYPE = "EDGE_ENDPOINT_FINDINGS_TYPE";
  private static final String EDGE_FINDINGS_TYPE_FINDING = "EDGE_FINDINGS_TYPE_FINDING";

  static final String GREEN = "GREEN";
  static final String ORANGE = "ORANGE";
  static final String YELLOW = "YELLOW";
  static final String RED = "RED";

  static final String CATEGORY_CREDENTIALS = "credentials";

  /**
   * Maps a redacted command-line flag to the inject content field it was resolved from, for {@link
   * #injectorCommandLine}. Mirrors the flags NetExec/Nmap contracts expose.
   */
  private static final Map<String, String> COMMAND_FLAG_TO_FIELD_KEY =
      Map.ofEntries(
          Map.entry("-u", "username"),
          Map.entry("--user", "username"),
          Map.entry("--username", "username"),
          Map.entry("-p", "password"),
          Map.entry("--pass", "password"),
          Map.entry("--password", "password"),
          Map.entry("-H", "hash"),
          Map.entry("--hash", "hash"),
          Map.entry("--ntlm", "hash"),
          Map.entry("-d", "domain"),
          Map.entry("--domain", "domain"));

  /** Fields partially masked (rather than shown in full) once unredacted in the command line. */
  private static final Map<String, PrimitiveType> FIELD_KEY_TO_MASKED_TYPE =
      Map.of(
          "password", PrimitiveType.Password,
          "hash", PrimitiveType.Hash);

  private static final Pattern REDACTED_FLAG_PATTERN =
      Pattern.compile("(--?[A-Za-z][A-Za-z-]*)(\\s+)(\\*+)");

  private static final String PUBLISHED_TRACE_PREFIX = "the inject has been published";

  private static final String SHARE_TYPE = "share";
  private static final String FILE_TYPE = "file";

  private final AttackPathExecutionRepository executionRepository;
  private final AttackPathFindingRepository findingRepository;
  private final AttackPathExecutionRemediationRepository executionRemediationRepository;
  private final InjectorContractRepository injectorContractRepository;
  private final StepRepository stepRepository;
  private final PayloadMapper payloadMapper;
  private final AttackPathSecurityPlatformResolver securityPlatformResolver;
  private final AttackPathKillChainResolver killChainResolver;
  private final ConditionRepository conditionRepository;
  private final AssetRepository assetRepository;
  private final InjectStatusRepository injectStatusRepository;
  private final InjectVisibleStatusService injectVisibleStatusService;
  private final InjectRepository injectRepository;
  private final PayloadRepository payloadRepository;

  /**
   * Above this many executions a simulation is served collapsed by default. Tied to the front
   * render ceiling, not the backend latency: a full graph of more nodes than this is not
   * renderable.
   */
  @Value("${openaev.attackpath.collapse-threshold:20000}")
  private long collapseThreshold;

  /**
   * Graph for a simulation, choosing the mode: {@code full} or {@code collapsed} forces it,
   * otherwise a large simulation (more executions than the collapse threshold) is served collapsed.
   * A cheap indexed {@code COUNT} decides; it costs a fraction of the collapsed rebuild.
   *
   * <p>{@code graphVersion} is the cursor the snapshot is labelled with, read by the caller BEFORE
   * this call so it can only ever lag the rows, never lead them (see {@link AttackPathDTO}).
   */
  @Transactional(readOnly = true)
  public AttackPathDTO buildGraph(String simulationId, String requestedMode, long graphVersion) {
    // Both branches call the private bodies, never the public transactional twins: an intra-class
    // call bypasses the Spring proxy, so the inner annotation would be silently inert.
    return resolveCollapsed(simulationId, requestedMode)
        ? collapsedGraph(simulationId, graphVersion)
        : fullGraph(simulationId, graphVersion);
  }

  /**
   * The same graph for callers that do not follow a cursor (unit tests, the benchmark): the DTO's
   * {@code graphVersion} is 0, which a client reads as "no cursor, poll from the start".
   */
  @Transactional(readOnly = true)
  public AttackPathDTO buildGraph(String simulationId, String requestedMode) {
    return resolveCollapsed(simulationId, requestedMode)
        ? collapsedGraph(simulationId, 0)
        : fullGraph(simulationId, 0);
  }

  /**
   * The tenant a graph's contracts are read in: the one its execution rows carry. A simulation
   * belongs to one tenant, while the request scope can span several, and the contracts the graph
   * names and tags its nodes from exist once per tenant. Null for no row, in which case no contract
   * is named and none is read.
   */
  private static String tenantOf(List<AttackPathExecutionRow> executions) {
    return executions.isEmpty() ? null : executions.get(0).tenantId();
  }

  private boolean resolveCollapsed(String simulationId, String requestedMode) {
    if ("collapsed".equals(requestedMode)) {
      return true;
    }
    if ("full".equals(requestedMode)) {
      return false;
    }
    return executionRepository.countExecutions(simulationId) > collapseThreshold;
  }

  /**
   * Summaries of the simulations that have attack-path data in the caller's tenant, for the picker.
   * When {@code scenarioId} is given (scenario context, #6647 B0), the list is restricted to that
   * scenario's simulations; otherwise every simulation with attack-path data in the tenant.
   */
  @Transactional(readOnly = true)
  public List<AttackPathSimSummaryRow> listSimulations(String scenarioId) {
    return (scenarioId == null || scenarioId.isBlank())
        ? executionRepository.findSimulationSummaries()
        : executionRepository.findSimulationSummariesByScenario(scenarioId);
  }

  /**
   * A page of a widget category's findings for the drawer (issue 5048). Reads the page of findings
   * of the category's types (restricted to those a producing execution links to, the same invariant
   * as the graph reads), then attaches each finding's producing-execution ids and its endpoint's
   * map node id for cross-focus, and masks the value for the credentials category (a credential
   * value never leaves the server in the clear). An unknown category yields an empty page.
   */
  @Transactional(readOnly = true)
  public AttackPathFindingPageDTO listFindings(
      String simulationId, String category, Pageable pageable) {
    Set<String> types = categoryTypes(category);
    if (types.isEmpty()) {
      return new AttackPathFindingPageDTO(List.of(), 0);
    }
    Page<AttackPathFindingListRow> page =
        findingRepository.findPageByTypes(simulationId, types, pageable);
    List<AttackPathFindingListRow> rows = page.getContent();
    FindingLinkData links = findingLinks(rows);
    boolean maskValue = CATEGORY_CREDENTIALS.equalsIgnoreCase(category);
    List<AttackPathFindingItemDTO> items =
        rows.stream()
            .map(
                r ->
                    new AttackPathFindingItemDTO(
                        r.type(),
                        maskValue
                            ? SensitiveValueMaskingUtils.maskIfNeeded(r.type(), r.value())
                            : r.value(),
                        r.endpointKey(),
                        AttackPathIds.endpointNode(r.endpointKey()),
                        links.executionIds().getOrDefault(r.id(), List.of()),
                        links.verdicts().get(r.id())))
            .toList();
    return new AttackPathFindingPageDTO(items, page.getTotalElements());
  }

  /**
   * One execution's Result &amp; Terminal detail for the drawer (issue 5048), from the frozen
   * snapshot (never the live inject). Reads the execution row (the only read that loads the heavy
   * {@code command}/{@code terminal_output}) and its produced findings, then masks the credential
   * secrets it surfaced in the command, the output, and the finding values. Returns {@code null}
   * when the execution is not in the caller's simulation (the controller maps that to 404).
   */
  @Transactional(readOnly = true)
  public AttackPathExecutionDetailDTO executionDetail(String simulationId, String executionId) {
    AttackPathExecution e =
        executionRepository.findByIdAndSimulationId(executionId, simulationId).orElse(null);
    if (e == null) {
      return null;
    }
    // Result tab: the findings this execution produced (credential values masked). Each finding
    // carries this execution's own verdict triple (single producer, no cross-execution
    // aggregation).
    AttackPathFindingVerdictsDTO executionVerdicts =
        toVerdictsDto(
            AttackPathFindingVerdicts.ofExecution(
                e.getPreventionStatus(),
                e.getDetectionStatus(),
                e.getVulnerabilityStatus(),
                e.getLoggingStatus()));
    List<AttackPathExecutionFindingItemDTO> findings = new ArrayList<>();
    for (AttackPathEndpointFindingRow f : findingRepository.findByExecutionId(executionId)) {
      boolean credential = CATEGORY_CREDENTIALS.equals(f.type());
      findings.add(
          new AttackPathExecutionFindingItemDTO(
              f.type(),
              credential ? SensitiveValueMaskingUtils.maskIfNeeded(f.type(), f.value()) : f.value(),
              executionVerdicts));
    }
    // Mask, in the free-text command and output, the secrets of every credential discovered on this
    // endpoint: an execution's command references its endpoint's credentials, not only the ones it
    // links to, so endpoint-scoped masking never leaves a known secret in the clear.
    Set<String> secrets = new HashSet<>();
    for (AttackPathEndpointFindingVerdictRow f :
        findingRepository.findByEndpoint(simulationId, e.getTargetKey())) {
      if (CATEGORY_CREDENTIALS.equals(f.type())) {
        String secret = credentialSecret(f.value());
        if (secret != null && !secret.isEmpty()) {
          secrets.add(secret);
        }
      }
    }
    // ATT&CK techniques of the run's injector contract, for the drawer's technique chips. One
    // bounded lookup by the frozen contract external id (the accessor matches on id OR external id,
    // so the external id is passed for both).
    List<AttackPathAttackPatternDTO> attackPatterns = new ArrayList<>();
    if (e.getContractExternalId() != null) {
      // Resolved in the execution's own tenant, not the request's ambient scope: a built-in
      // contract id repeats across tenants (#8485), and the caller's scope can legitimately span
      // several.
      injectorContractRepository
          .findByIdOrExternalIdAndTenant(
              e.getContractExternalId(), e.getContractExternalId(), e.getTenant().getId())
          .ifPresent(
              contract ->
                  contract
                      .getAttackPatterns()
                      .forEach(
                          pattern ->
                              attackPatterns.add(
                                  new AttackPathAttackPatternDTO(
                                      pattern.getExternalId(), pattern.getName()))));
    }
    // Detection remediations snapshot frozen at step-run time (never from the live payload).
    // The mapper still carries the EE gate: an inactive licence yields an empty list.
    List<DetectionRemediationOutput> detectionRemediations =
        e.getStepId() == null
            ? List.of()
            : payloadMapper.applyDetectionRemediationLicenseGate(
                toDetectionRemediationOutputsFromSnapshot(e.getStepId(), e.getPayloadId()));
    // "Action details" opens the run's inject. The frozen row no longer stores the injectId (it is
    // a
    // live ref), so resolve it from the durable step the row is keyed by: the engine writes
    // inject_id
    // into step_data at run. Null (e.g. a not-yet-committed run) simply hides the front's button.
    String injectId =
        e.getStepId() == null
            ? null
            : stepRepository.findInjectIdByStepId(e.getStepId()).orElse(null);
    // Same resolution as the graph feed's (see applyExecutionStatuses), for the single row here:
    // the status as the reader sees it, and whether they get the inject's global traces, which a
    // reconstructed injector command line is read from.
    InjectStatus injectStatus =
        injectId == null ? null : injectStatusRepository.findByInjectId(injectId).orElse(null);
    InjectVisibleStatusService.VisibleStatus visible =
        injectStatus == null ? null : injectVisibleStatusService.visibleStatus(injectStatus);
    return new AttackPathExecutionDetailDTO(
        e.getPayloadName(),
        e.getStepId(),
        injectId,
        e.getPayloadId(),
        e.getAgentName(),
        e.getAgentPrivilege(),
        attackPatterns,
        detectionRemediations,
        e.getTargetKey(),
        e.getTargetHostname(),
        e.getTargetIp(),
        e.getTargetPlatform(),
        e.getPreventionStatus(),
        e.getDetectionStatus(),
        e.getVulnerabilityStatus(),
        e.getLoggingStatus(),
        visible == null ? null : visible.status().name(),
        e.getExecutedAt() == null ? null : e.getExecutedAt().toString(),
        findings,
        securityPlatformResolver.resolve(e.getId(), e.getTenant().getId()),
        maskSecrets(e.getCommand(), secrets),
        maskSecrets(e.getTerminalOutput(), secrets),
        // A network injector (NetExec, Nmap…) never has its own `command` snapshot; reconstruct one
        // server-side instead of leaving the client to fetch the raw inject content itself. Not for
        // a reader who misses a target: the command line names every target.
        (visible != null
                && visible.showsGlobalTraces()
                && e.getPayloadId() == null
                && (e.getCommand() == null || e.getCommand().isBlank()))
            ? maskSecrets(injectorCommandLine(injectId), secrets)
            : null);
  }

  /**
   * Reconstructs a network injector's (NetExec, Nmap…) command line for display. Its own execution
   * trace always redacts every flag value with a blanket "***" (the injector doesn't know which of
   * its args are safe to print); this un-redacts the flags we recognize using the inject's own
   * resolved content, applying our own partial-reveal mask (password/hash) instead of the
   * injector's blanket one. Done entirely server-side so the raw credential value is never sent to
   * the client, unlike reconstructing it client-side from the raw inject content.
   *
   * @return null when there is no matching trace or nothing to unmask
   */
  private String injectorCommandLine(String injectId) {
    return injectorCommandLines(Set.of(injectId)).get(injectId);
  }

  /** {@link #injectorCommandLine} for many injects, in two reads. */
  Map<String, String> injectorCommandLines(Set<String> injectIds) {
    if (injectIds.isEmpty()) {
      return Map.of();
    }
    // Only the first global messages of each inject can be the command: the later ones, scan
    // outputs among them, are dropped as they are read.
    Map<String, List<String>> globalMessages = new HashMap<>();
    try (Stream<InjectStatusRepository.AgentlessTrace> traces =
        injectStatusRepository.streamAgentlessTracesByInjectIds(injectIds)) {
      traces
          .filter(trace -> trace.getIdentifiers() == null || trace.getIdentifiers().length == 0)
          .forEach(
              trace -> {
                List<String> messages =
                    globalMessages.computeIfAbsent(trace.getInjectId(), k -> new ArrayList<>());
                if (messages.size() < COMMAND_TRACE_CANDIDATES) {
                  messages.add(trace.getMessage());
                }
              });
    }
    Map<String, String> rawCommandLines = new HashMap<>();
    globalMessages.forEach(
        (injectId, messages) -> {
          String raw = findCommandTraceMessage(messages);
          if (raw != null) {
            rawCommandLines.put(injectId, raw);
          }
        });
    if (rawCommandLines.isEmpty()) {
      return Map.of();
    }
    Map<String, ObjectNode> contents = new HashMap<>();
    for (InjectRepository.InjectContent inject :
        injectRepository.findContentsByIds(rawCommandLines.keySet())) {
      if (inject.getContent() != null) {
        contents.put(inject.getId(), inject.getContent());
      }
    }
    Map<String, String> commandLines = new HashMap<>();
    rawCommandLines.forEach(
        (injectId, raw) -> {
          ObjectNode content = contents.get(injectId);
          commandLines.put(injectId, content == null ? raw : unmaskCommandLine(raw, content));
        });
    return commandLines;
  }

  /**
   * The first trace is always the "published, waiting to be consumed" boilerplate; the next one is
   * the tool invocation itself (then "executed against target…", "succeeded: …", etc.) — this
   * ordering holds across every injector observed (NetExec, Nmap), there being no structured "this
   * is the command" marker on a trace to key off instead.
   */
  private static String findCommandTraceMessage(List<String> messages) {
    if (messages.isEmpty()) {
      return null;
    }
    String first = messages.get(0);
    boolean firstIsBoilerplate =
        first != null && first.toLowerCase(Locale.ROOT).startsWith(PUBLISHED_TRACE_PREFIX);
    if (!firstIsBoilerplate) {
      return first;
    }
    return messages.size() > 1 ? messages.get(1) : null;
  }

  /**
   * Replaces each redacted "-&lt;flag&gt; ***" in the injector's own trace with the real value,
   * partially revealed by {@link SensitiveValueMaskingUtils} for the fields we mask, in full for
   * every other recognized field (e.g. username). Any unrecognized flag, or a recognized flag we
   * have no resolved value for, is left exactly as the injector logged it.
   */
  private static String unmaskCommandLine(String commandLine, ObjectNode injectContent) {
    Matcher matcher = REDACTED_FLAG_PATTERN.matcher(commandLine);
    StringBuilder result = new StringBuilder();
    while (matcher.find()) {
      String flag = matcher.group(1);
      String whitespace = matcher.group(2);
      String fieldKey = COMMAND_FLAG_TO_FIELD_KEY.get(flag);
      JsonNode fieldValueNode = fieldKey == null ? null : injectContent.get(fieldKey);
      String fieldValue = fieldValueNode == null ? null : fieldValueNode.asText();
      String replacement;
      if (fieldValue == null || fieldValue.isBlank()) {
        replacement = matcher.group();
      } else {
        PrimitiveType maskedType = FIELD_KEY_TO_MASKED_TYPE.get(fieldKey);
        String displayValue =
            maskedType == null
                ? fieldValue
                : SensitiveValueMaskingUtils.maskIfNeeded(maskedType, fieldValue);
        replacement = flag + whitespace + displayValue;
      }
      matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
    }
    matcher.appendTail(result);
    return result.toString();
  }

  /** The secret half of a {@code username:password} credential value (never shown in the clear). */
  static String credentialSecret(String value) {
    if (value == null) {
      return null;
    }
    int separator = value.indexOf(':');
    return separator >= 0 ? value.substring(separator + 1) : null;
  }

  /**
   * Replaces each known credential secret with {@link SensitiveValueMaskingUtils#MASK} wherever it
   * appears in free text. Structured values go through {@link
   * SensitiveValueMaskingUtils#maskIfNeeded(String, String)} instead, which knows their composition
   * and masks only their secret segment; here there is no structure to read, so the secret
   * substrings are substituted one by one, with the same mask so the rendering stays consistent.
   */
  static String maskSecrets(String text, Set<String> secrets) {
    if (text == null || secrets.isEmpty()) {
      return text;
    }
    String masked = text;
    // Longest secret first, so a secret that is a substring of another does not corrupt the longer
    // one before it is masked (e.g. "pass" must not break "password").
    for (String secret :
        secrets.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList()) {
      masked = masked.replace(secret, SensitiveValueMaskingUtils.MASK);
    }
    return masked;
  }

  /**
   * The producing-execution ids per finding for a page of rows, from a single link read. The
   * finding ids come from a tenant-scoped page, so the read is already bounded to the tenant.
   */
  private FindingLinkData findingLinks(List<AttackPathFindingListRow> rows) {
    if (rows.isEmpty()) {
      return new FindingLinkData(Map.of(), Map.of());
    }
    List<String> findingIds = rows.stream().map(AttackPathFindingListRow::id).toList();
    Map<String, List<String>> executionIds = new LinkedHashMap<>();
    Map<String, List<AttackPathFindingVerdicts.Verdicts>> producers = new LinkedHashMap<>();
    for (AttackPathFindingExecutionRow link : findingRepository.findExecutionLinks(findingIds)) {
      executionIds
          .computeIfAbsent(link.findingId(), k -> new ArrayList<>())
          .add(link.executionId());
      producers
          .computeIfAbsent(link.findingId(), k -> new ArrayList<>())
          .add(
              AttackPathFindingVerdicts.ofExecution(
                  link.preventionStatus(),
                  link.detectionStatus(),
                  link.vulnerabilityStatus(),
                  link.loggingStatus()));
    }
    Map<String, AttackPathFindingVerdictsDTO> verdicts = new LinkedHashMap<>();
    producers.forEach(
        (id, list) -> verdicts.put(id, toVerdictsDto(AttackPathFindingVerdicts.aggregate(list))));
    return new FindingLinkData(executionIds, verdicts);
  }

  /** The producing-execution ids and the worst-of verdict, per finding row of a drawer page. */
  private record FindingLinkData(
      Map<String, List<String>> executionIds, Map<String, AttackPathFindingVerdictsDTO> verdicts) {}

  /**
   * The finding types each product widget aggregates (spec 5048 section 2:
   * Files/Credentials/Users/CVEs; Endpoints is a separate endpoint-group read, not a finding type).
   * {@code port} is a graph finding type but not a product widget, so it has no category here. Any
   * other category is treated as a literal finding type (data-driven, mirroring the front's cards),
   * so a category matching no finding type yields an empty page.
   */
  private static Set<String> categoryTypes(String category) {
    if (category == null) {
      return Set.of();
    }
    return switch (category.toLowerCase(Locale.ROOT)) {
      case CATEGORY_CREDENTIALS -> Set.of("credentials");
      case "users" -> Set.of("username", "admin_username");
      case "cves" -> Set.of("cve");
      case "shares" -> Set.of(SHARE_TYPE);
      case "files" -> Set.of(FILE_TYPE);
      // Any other category is a literal finding type (data-driven, mirroring the front's cards),
      // so the "Text fields"/etc. cards open a populated drawer instead of an empty one.
      default -> Set.of(category.toLowerCase(Locale.ROOT));
    };
  }

  private List<DetectionRemediationOutput> toDetectionRemediationOutputsFromSnapshot(
      String stepId, String payloadId) {
    List<AttackPathExecutionRemediation> snapshots =
        executionRemediationRepository.findByStepId(stepId);
    if (snapshots.isEmpty()) {
      return List.of();
    }

    Set<String> platformIds =
        snapshots.stream()
            .map(AttackPathExecutionRemediation::getSecurityPlatformId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    Map<String, String> platformNamesById = new HashMap<>();
    if (!platformIds.isEmpty()) {
      assetRepository
          .findAllById(platformIds)
          .forEach(asset -> platformNamesById.put(asset.getId(), asset.getName()));
    }

    return snapshots.stream()
        .map(
            snapshot ->
                DetectionRemediationOutput.builder()
                    .id(snapshot.getId())
                    .payloadId(payloadId)
                    .securityPlatformId(snapshot.getSecurityPlatformId())
                    .securityPlatformName(
                        platformNamesById.getOrDefault(snapshot.getSecurityPlatformId(), null))
                    .values(snapshot.getValues())
                    .authorRule(snapshot.getAuthorRule())
                    .build())
        .toList();
  }

  @Transactional(readOnly = true)
  public AttackPathDTO buildGraph(String simulationId) {
    return fullGraph(simulationId, 0);
  }

  private AttackPathDTO fullGraph(String simulationId, long graphVersion) {
    List<AttackPathExecutionRow> executions = executionRepository.findGraphRows(simulationId);
    List<AttackPathFindingRow> findings = findingRepository.findGraphRows(simulationId);
    return assemble(executions, findings, graphVersion);
  }

  /**
   * Expand one endpoint into its finding-type nodes and finding nodes, from a single indexed read.
   * {@code endpointKey} is the asset id or the raw value of a discovered endpoint.
   */
  @Transactional(readOnly = true)
  public AttackPathExpandDTO expandEndpoint(String simulationId, String endpointKey) {
    List<AttackPathEndpointFindingVerdictRow> findings =
        findingRepository.findByEndpoint(simulationId, endpointKey);
    String assetNodeId = AttackPathIds.endpointNode(endpointKey);
    Map<String, AttackPathNodeDTO> typeNodes = new LinkedHashMap<>();
    Map<String, AttackPathNodeDTO> findingNodes = new LinkedHashMap<>();
    Map<String, List<AttackPathFindingVerdicts.Verdicts>> producersByFinding = new HashMap<>();
    for (AttackPathEndpointFindingVerdictRow f : findings) {
      String typeNodeId = AttackPathIds.findingTypeNode(f.type(), endpointKey);
      typeNodes.computeIfAbsent(typeNodeId, id -> findingTypeNode(id, f.type(), assetNodeId));
      String findingNodeId = AttackPathIds.findingNode(f.type(), f.value());
      AttackPathNodeDTO findingDrawerNode =
          findingNodes.computeIfAbsent(
              findingNodeId, id -> findingNode(id, f.type(), f.value(), typeNodeId, assetNodeId));
      // A real finding among the (type, value) producers wins over an output-only one (ADR-004).
      if (f.isFinding()) {
        findingDrawerNode.setIsFinding(true);
      }
      producersByFinding
          .computeIfAbsent(findingNodeId, id -> new ArrayList<>())
          .add(
              AttackPathFindingVerdicts.ofExecution(
                  f.preventionStatus(),
                  f.detectionStatus(),
                  f.vulnerabilityStatus(),
                  f.loggingStatus()));
    }
    // Worst-of across every producer of the (type, value) on this endpoint.
    findingNodes.forEach(
        (id, node) ->
            node.setVerdicts(
                toVerdictsDto(AttackPathFindingVerdicts.aggregate(producersByFinding.get(id)))));
    return new AttackPathExpandDTO(
        new ArrayList<>(typeNodes.values()), new ArrayList<>(findingNodes.values()));
  }

  /**
   * An endpoint's relations: the executions targeting it (as feed nodes) and the grouped edges into
   * it, from a single indexed read. {@code targetKey} is the asset id or the raw value.
   */
  @Transactional(readOnly = true)
  public AttackPathEndpointRelationsDTO endpointRelations(
      String simulationId, String targetKey, Pageable pageable) {
    // The edges come from every execution, the feed from one page of them: an endpoint's in-degree
    // is small and its edges reference execution ids across page boundaries, so paging them would
    // hand the client edges pointing at rows it has not fetched.
    List<AttackPathExecutionRow> allExecutions =
        executionRepository.findByTarget(simulationId, targetKey);
    String targetNodeId = AttackPathIds.endpointNode(targetKey);
    Map<String, AttackPathEdges> edges = new LinkedHashMap<>();
    for (AttackPathExecutionRow e : allExecutions) {
      String sourceNodeId = sourceNodeId(e);
      String edgeId = AttackPathIds.executionsEdge(sourceNodeId, targetNodeId);
      AttackPathEdges edge =
          edges.computeIfAbsent(edgeId, id -> executionEdge(id, sourceNodeId, targetNodeId));
      edge.setCount(edge.getCount() + 1);
      edge.getExecutionIds().add(e.id());
    }

    List<AttackPathExecutionRow> page =
        executionRepository.findPageByTarget(simulationId, targetKey, pageable);
    Map<String, AttackPathNodeDTO> feedByExecutionId = new LinkedHashMap<>();
    for (AttackPathExecutionRow e : page) {
      feedByExecutionId.put(e.id(), executionFeedNode(e));
    }
    String tenantId = tenantOf(page);
    applyContractNames(page, feedByExecutionId, tenantId);
    applyExecutionStatuses(page, feedByExecutionId);
    applyPayloadIconMetadata(page, feedByExecutionId);
    applyFeedAttackPatterns(
        page, feedByExecutionId, loadPatternsByContract(feedContractIds(page), tenantId));
    return new AttackPathEndpointRelationsDTO(
        new ArrayList<>(feedByExecutionId.values()),
        new ArrayList<>(edges.values()),
        executionRepository.countByTarget(simulationId, targetKey));
  }

  /**
   * The full-mode rebuild pass, over whatever rows it is handed. Package-private rather than
   * private because {@link AttackPathDeltaService} runs it over the rows that CHANGED, which is
   * what makes "snapshot(v) + delta(v→w) ≡ snapshot(w)" hold by construction: the delta cannot
   * drift from the snapshot's node shapes, ids or field set, because it is the same code. The
   * aggregates a subset of rows cannot compute (endpoint colour, edge counts, counters) are the
   * delta service's job to recompute over the whole affected endpoints.
   *
   * <p>The contracts the graph names and tags its nodes from are read in the tenant the rows carry.
   *
   * <p>{@code graphVersion} labels a snapshot; a delta passes 0, because it carries its own cursor
   * in {@code AttackPathDeltaDTO#newVersion} and never ships this record to a client.
   */
  AttackPathDTO assemble(
      List<AttackPathExecutionRow> executions,
      List<AttackPathFindingRow> findings,
      long graphVersion) {
    String tenantId = tenantOf(executions);
    Map<String, AttackPathNodeDTO> nodes = new LinkedHashMap<>();
    Map<String, AttackPathEdges> edges = new LinkedHashMap<>();
    Map<String, AttackPathNodeDTO> feedByExecutionId = new LinkedHashMap<>();
    Map<String, List<AttackPathExecutionRow>> byTarget = new LinkedHashMap<>();
    // injector node id -> every contract that injector ran, so a node's techniques are their union.
    Map<String, Set<String>> contractsByInjectorNode = new LinkedHashMap<>();

    // Pass over executions: injector/source nodes, grouped execution edges, feed entries.
    for (AttackPathExecutionRow e : executions) {
      byTarget.computeIfAbsent(e.targetKey(), k -> new ArrayList<>()).add(e);

      String sourceNodeId = sourceNode(e, nodes);
      if (SOURCE_INJECTOR.equals(e.sourceKind()) && e.contractExternalId() != null) {
        contractsByInjectorNode
            .computeIfAbsent(sourceNodeId, k -> new LinkedHashSet<>())
            .add(e.contractExternalId());
      }
      String targetNodeId = AttackPathIds.endpointNode(e.targetKey());

      String edgeId = AttackPathIds.executionsEdge(sourceNodeId, targetNodeId);
      AttackPathEdges edge =
          edges.computeIfAbsent(edgeId, id -> executionEdge(id, sourceNodeId, targetNodeId));
      edge.setCount(edge.getCount() + 1);
      edge.getExecutionIds().add(e.id());

      feedByExecutionId.put(e.id(), executionFeedNode(e));
    }
    applyKillChain(executions, feedByExecutionId);
    applyEventDependencies(executions, findings, feedByExecutionId);
    Map<String, String> contractNames = applyContractNames(executions, feedByExecutionId, tenantId);
    applyExecutionStatuses(executions, feedByExecutionId);
    applyPayloadIconMetadata(executions, feedByExecutionId);
    // ONE batched technique read serves both the feed nodes (here) and the injector nodes
    // (resolveInjectorAttackPatterns below): the feed's contract set is a superset of the
    // injector-node one, so the full pass keeps its constant query count.
    Map<String, List<AttackPathAttackPatternDTO>> patternsByContract =
        loadPatternsByContract(feedContractIds(executions), tenantId);
    applyFeedAttackPatterns(executions, feedByExecutionId, patternsByContract);
    applyInjectorNodeLabels(nodes, contractsByInjectorNode, contractNames);

    // Endpoint (ASSET) nodes, with attributes and colour from the executions targeting them.
    for (Map.Entry<String, List<AttackPathExecutionRow>> entry : byTarget.entrySet()) {
      String nodeId = AttackPathIds.endpointNode(entry.getKey());
      nodes.put(nodeId, assetNode(nodeId, entry.getKey(), entry.getValue()));
    }

    // Single pass over findings: finding-type nodes, finding nodes (deduped by type+value), finding
    // edges, the execution -> finding-node cross-reference, and the counters. No extra query,
    // no second walk of the findings.
    Map<String, AttackPathExecutionRow> executionById = new HashMap<>();
    for (AttackPathExecutionRow e : executions) {
      executionById.putIfAbsent(e.id(), e);
    }
    Map<String, List<AttackPathFindingVerdicts.Verdicts>> producersByFindingNode = new HashMap<>();
    List<AttackPathNodeDTO> staticFindings = new ArrayList<>();
    Set<String> seenFindingNodes = new HashSet<>();
    Map<String, List<String>> findingNodeIdsByExecution = new LinkedHashMap<>();
    Set<String> credentialKeys = new HashSet<>();
    Set<String> userKeys = new HashSet<>();
    Set<String> cveKeys = new HashSet<>();
    Set<String> portKeys = new HashSet<>();
    Set<String> shareKeys = new HashSet<>();
    Set<String> fileKeys = new HashSet<>();
    for (AttackPathFindingRow f : findings) {
      String assetNodeId = AttackPathIds.endpointNode(f.endpointKey());
      String typeNodeId = AttackPathIds.findingTypeNode(f.type(), f.endpointKey());
      nodes.computeIfAbsent(typeNodeId, id -> findingTypeNode(id, f.type(), assetNodeId));

      edges.computeIfAbsent(
          AttackPathIds.endpointFindingTypeEdge(f.type(), f.endpointKey()),
          id -> plainEdge(id, assetNodeId, typeNodeId, EDGE_ENDPOINT_FINDINGS_TYPE));

      String findingNodeId = AttackPathIds.findingNode(f.type(), f.value());
      AttackPathNodeDTO findingNode =
          nodes.computeIfAbsent(
              findingNodeId, id -> findingNode(id, f.type(), f.value(), typeNodeId, assetNodeId));
      if (seenFindingNodes.add(findingNodeId)) {
        staticFindings.add(findingNode);
      }
      // A node dedups (type, value) across endpoints and both flags: a real finding among its
      // producers wins over an output-only one (ADR-004).
      if (f.isFinding()) {
        findingNode.setIsFinding(true);
      }

      // Accumulate each producing execution's verdict for the cross-endpoint worst-of on the node.
      AttackPathExecutionRow producer = executionById.get(f.executionId());
      if (producer != null) {
        producersByFindingNode
            .computeIfAbsent(findingNodeId, k -> new ArrayList<>())
            .add(
                AttackPathFindingVerdicts.ofExecution(
                    producer.preventionStatus(),
                    producer.detectionStatus(),
                    producer.vulnerabilityStatus(),
                    producer.loggingStatus()));
      }

      edges.computeIfAbsent(
          AttackPathIds.findingTypeFindingEdge(f.type(), f.endpointKey(), f.value()),
          id -> plainEdge(id, typeNodeId, findingNodeId, EDGE_FINDINGS_TYPE_FINDING));

      List<String> produced =
          findingNodeIdsByExecution.computeIfAbsent(f.executionId(), k -> new ArrayList<>());
      if (!produced.contains(findingNodeId)) {
        produced.add(findingNodeId);
      }

      // Counters, distinct by (type, value) so the same value across endpoints counts once
      // (plan §4 / D2). The type is a fixed prefix per category, so "|" cannot cause a collision.
      String counterKey = f.type() + "|" + f.value();
      switch (f.type()) {
        case "credentials" -> credentialKeys.add(counterKey);
        case "username", "admin_username" -> userKeys.add(counterKey);
        case "cve" -> cveKeys.add(counterKey);
        case "port" -> portKeys.add(counterKey);
        case SHARE_TYPE -> shareKeys.add(counterKey);
        case FILE_TYPE -> fileKeys.add(counterKey);
        default -> {
          // other finding types do not feed a top-bar counter
        }
      }
    }

    // Worst-of verdict on each FINDING node, across all its producing executions (cross-endpoint).
    staticFindings.forEach(
        node ->
            node.setVerdicts(
                toVerdictsDto(
                    AttackPathFindingVerdicts.aggregate(
                        producersByFindingNode.getOrDefault(node.getId(), List.of())))));

    // Wire the execution -> findings cross-reference onto the feed nodes.
    findingNodeIdsByExecution.forEach(
        (executionId, findingNodeIds) -> {
          AttackPathNodeDTO feedNode = feedByExecutionId.get(executionId);
          if (feedNode != null) {
            feedNode.setFindingsNodeIds(findingNodeIds);
          }
        });

    resolveInjectorAttackPatterns(nodes, contractsByInjectorNode, patternsByContract);
    applyEndpointCriticality(nodes);

    AttackPathCounters counters =
        new AttackPathCounters(
            byTarget.size(),
            credentialKeys.size(),
            userKeys.size(),
            cveKeys.size(),
            portKeys.size(),
            shareKeys.size(),
            fileKeys.size());
    return new AttackPathDTO(
        staticFindings,
        new ArrayList<>(feedByExecutionId.values()),
        new ArrayList<>(nodes.values()),
        new ArrayList<>(edges.values()),
        counters,
        "full",
        graphVersion);
  }

  /**
   * The one tenant the metadata rows of a simulation carry, null for no row. A simulation belongs
   * to one tenant, so rows of two tenants are an inconsistent store: the contracts of the graph are
   * read in a single tenant, and the read refuses to pick one.
   */
  private static String singleTenantOf(String simulationId, List<AttackPathInjectorMetaRow> rows) {
    Set<String> tenantIds = new LinkedHashSet<>();
    for (AttackPathInjectorMetaRow meta : rows) {
      tenantIds.add(meta.tenantId());
    }
    if (tenantIds.size() > 1) {
      throw new IllegalStateException(
          "The injector executions of simulation " + simulationId + " span more than one tenant");
    }
    return tenantIds.isEmpty() ? null : tenantIds.iterator().next();
  }

  /**
   * The collapsed injector nodes get the same type and techniques as the full graph, but their
   * source rows are never materialized (the edges are grouped), so a small distinct read supplies
   * the per-injector metadata before the shared technique resolution runs.
   */
  void enrichCollapsedInjectors(String simulationId, Map<String, AttackPathNodeDTO> nodes) {
    Map<String, Set<String>> contractsByInjectorNode = new LinkedHashMap<>();
    Set<String> externalIds = new HashSet<>();
    List<AttackPathInjectorMetaRow> metaRows =
        executionRepository.findInjectorMetadata(simulationId);
    String tenantId = singleTenantOf(simulationId, metaRows);
    for (AttackPathInjectorMetaRow meta : metaRows) {
      String nodeId = AttackPathIds.injectorNode(meta.sourceInjector(), meta.contractExternalId());
      AttackPathNodeDTO injectorNode = nodes.get(nodeId);
      if (injectorNode == null) {
        continue;
      }
      if (injectorNode.getInjectorType() == null) {
        injectorNode.setInjectorType(meta.injectorType());
      }
      if (meta.contractExternalId() != null) {
        contractsByInjectorNode
            .computeIfAbsent(nodeId, k -> new LinkedHashSet<>())
            .add(meta.contractExternalId());
        externalIds.add(meta.contractExternalId());
      }
    }
    applyInjectorNodeLabels(
        nodes, contractsByInjectorNode, resolveContractNames(externalIds, tenantId));
    resolveInjectorAttackPatterns(
        nodes, contractsByInjectorNode, loadPatternsByContract(externalIds, tenantId));
  }

  /**
   * Sets each injector node's ATT&CK techniques from its contracts, out of the caller-supplied
   * {@code patternsByContract} batch. A node's techniques are the union across every contract that
   * injector ran, deduped by technique id, since one injector can run several contracts in a
   * simulation. An empty batch means no injector contract resolved a technique, so nothing to set.
   */
  private void resolveInjectorAttackPatterns(
      Map<String, AttackPathNodeDTO> nodes,
      Map<String, Set<String>> contractsByInjectorNode,
      Map<String, List<AttackPathAttackPatternDTO>> patternsByContract) {
    if (patternsByContract.isEmpty()) {
      return;
    }
    contractsByInjectorNode.forEach(
        (nodeId, contractIds) -> {
          Map<String, AttackPathAttackPatternDTO> deduped = new LinkedHashMap<>();
          for (String contractId : contractIds) {
            patternsByContract
                .getOrDefault(contractId, List.of())
                .forEach(p -> deduped.putIfAbsent(p.externalId(), p));
          }
          if (!deduped.isEmpty()) {
            nodes.get(nodeId).setAttackPatterns(new ArrayList<>(deduped.values()));
          }
        });
  }

  /**
   * The {@code contract external id -> ATT&CK techniques} map for a set of contracts, in one
   * batched read. Shared by the injector-node and feed-node technique resolutions so each graph
   * pass pays for at most one such query per consumer. Empty input means no query at all. Read in
   * {@code tenantId}, the simulation's tenant: an external id repeats across tenants.
   */
  private Map<String, List<AttackPathAttackPatternDTO>> loadPatternsByContract(
      Set<String> externalIds, String tenantId) {
    Map<String, List<AttackPathAttackPatternDTO>> patternsByContract = new HashMap<>();
    if (externalIds.isEmpty()) {
      return patternsByContract;
    }
    Objects.requireNonNull(tenantId, "a graph that names contracts has execution rows");
    injectorContractRepository
        .findInjectorAttackPatternsByExternalIdInAndTenant(externalIds, tenantId)
        .forEach(
            row ->
                patternsByContract
                    .computeIfAbsent(row.contractExternalId(), k -> new ArrayList<>())
                    .add(
                        new AttackPathAttackPatternDTO(
                            row.patternExternalId(), row.patternName())));
    return patternsByContract;
  }

  /**
   * Collapsed rebuild for a large simulation (issue 6647, ADR-003): the same {@link AttackPathDTO}
   * with {@code mode = collapsed}, built entirely from DB aggregations, so the per-execution and
   * per-finding rows are never materialized. Nodes are the injectors and one node per endpoint
   * (carrying its status and a per-type finding-count summary); edges are grouped; the
   * per-execution and per-finding lists are empty, and the front loads detail on click via the
   * expand/relations endpoints.
   */
  @Transactional(readOnly = true)
  public AttackPathDTO buildCollapsedGraph(String simulationId) {
    return collapsedGraph(simulationId, 0);
  }

  private AttackPathDTO collapsedGraph(String simulationId, long graphVersion) {
    List<AttackPathEndpointGroupRow> endpoints =
        executionRepository.findEndpointGroups(simulationId);
    List<AttackPathEdgeGroupRow> edges = executionRepository.findEdgeGroups(simulationId);
    List<AttackPathTypeCountRow> typeCounts = findingRepository.findTypeCounts(simulationId);
    List<AttackPathEndpointTypeCountRow> endpointTypeCounts =
        findingRepository.findEndpointTypeCounts(simulationId);

    Map<String, Map<String, Long>> findingCountsByEndpoint =
        findingCountsByEndpoint(endpointTypeCounts);

    Map<String, AttackPathNodeDTO> nodes = new LinkedHashMap<>();
    for (AttackPathEndpointGroupRow e : endpoints) {
      String nodeId = AttackPathIds.endpointNode(e.targetKey());
      AttackPathNodeDTO node = new AttackPathNodeDTO();
      node.setId(nodeId);
      node.setType(TYPE_ASSET);
      node.setRef(e.targetKey());
      node.setHostname(e.targetHostname());
      node.setIp(e.targetIp());
      node.setPlatform(e.targetPlatform());
      node.setLabel(
          e.targetHostname() != null && !e.targetHostname().isBlank()
              ? e.targetHostname()
              : e.targetKey());
      node.setStatus(collapsedColour(e.redCount(), e.yellowCount(), e.orangeCount()));
      node.setFindingCounts(findingCountsByEndpoint.get(e.targetKey()));
      nodes.put(nodeId, node);
    }

    List<AttackPathEdges> collapsedEdges = new ArrayList<>();
    for (AttackPathEdgeGroupRow g : edges) {
      String sourceNodeId = collapsedSourceNodeId(g);
      nodes.computeIfAbsent(sourceNodeId, id -> collapsedSourceNode(g, id));
      String targetNodeId = AttackPathIds.endpointNode(g.targetKey());
      AttackPathEdges edge =
          plainEdge(
              AttackPathIds.executionsEdge(sourceNodeId, targetNodeId),
              sourceNodeId,
              targetNodeId,
              EDGE_EXECUTIONS);
      edge.setCount((int) g.count());
      collapsedEdges.add(edge);
    }

    enrichCollapsedInjectors(simulationId, nodes);
    applyEndpointCriticality(nodes);
    nodes.values().forEach(AttackPathGraphService::applyChokepointScore);

    return new AttackPathDTO(
        List.of(),
        List.of(),
        new ArrayList<>(nodes.values()),
        collapsedEdges,
        collapsedCounters(endpoints.size(), typeCounts),
        "collapsed",
        graphVersion);
  }

  AttackPathCounters collapsedCounters(long endpoints, List<AttackPathTypeCountRow> typeCounts) {
    long credentials = 0;
    long users = 0;
    long cves = 0;
    long ports = 0;
    long shares = 0;
    long files = 0;
    for (AttackPathTypeCountRow t : typeCounts) {
      switch (t.type()) {
        case "credentials" -> credentials += t.distinctValues();
        case "username", "admin_username" -> users += t.distinctValues();
        case "cve" -> cves += t.distinctValues();
        case "port" -> ports += t.distinctValues();
        case SHARE_TYPE -> shares += t.distinctValues();
        case FILE_TYPE -> files += t.distinctValues();
        default -> {
          // other finding types do not feed a top-bar counter
        }
      }
    }
    return new AttackPathCounters(endpoints, credentials, users, cves, ports, shares, files);
  }

  /**
   * Worst-case severity of an endpoint's executions from the aggregated red/yellow/orange counts.
   */
  String collapsedColour(long redCount, long yellowCount, long orangeCount) {
    if (redCount > 0) {
      return RED;
    }
    if (yellowCount > 0) {
      return YELLOW;
    }
    if (orangeCount > 0) {
      return ORANGE;
    }
    return GREEN;
  }

  String collapsedSourceNodeId(AttackPathEdgeGroupRow g) {
    return SOURCE_INJECTOR.equals(g.sourceKind())
        ? AttackPathIds.injectorNode(g.sourceInjector(), g.contractExternalId())
        : AttackPathIds.endpointNode(g.sourceAssetId());
  }

  private AttackPathNodeDTO collapsedSourceNode(AttackPathEdgeGroupRow g, String id) {
    if (SOURCE_INJECTOR.equals(g.sourceKind())) {
      return node(id, TYPE_INJECTOR, g.sourceInjector());
    }
    // Agent/asset source: its frozen attributes, so a source-only endpoint is not a bare id. The
    // endpoint pass runs first and already put a richer target node for a source that is also a
    // target, so this computeIfAbsent only ever creates a node for a source-only endpoint.
    AttackPathNodeDTO sourceEndpoint = new AttackPathNodeDTO();
    sourceEndpoint.setId(id);
    sourceEndpoint.setType(TYPE_ASSET);
    sourceEndpoint.setRef(g.sourceAssetId());
    sourceEndpoint.setHostname(g.sourceHostname());
    sourceEndpoint.setIp(g.sourceIp());
    sourceEndpoint.setPlatform(g.sourcePlatform());
    sourceEndpoint.setLabel(g.sourceHostname() != null ? g.sourceHostname() : g.sourceAssetId());
    return sourceEndpoint;
  }

  private String sourceNodeId(AttackPathExecutionRow e) {
    return SOURCE_INJECTOR.equals(e.sourceKind())
        ? AttackPathIds.injectorNode(e.sourceInjector(), e.contractExternalId())
        : AttackPathIds.endpointNode(e.sourceAssetId());
  }

  private String sourceNode(AttackPathExecutionRow e, Map<String, AttackPathNodeDTO> nodes) {
    String id = sourceNodeId(e);
    if (SOURCE_INJECTOR.equals(e.sourceKind())) {
      nodes.computeIfAbsent(
          id,
          key -> {
            AttackPathNodeDTO injectorNode = node(key, TYPE_INJECTOR, e.sourceInjector());
            // The injector's real type, frozen on the row; attack patterns are resolved once
            // after the pass, batched, in resolveInjectorAttackPatterns.
            injectorNode.setInjectorType(e.injectorType());
            return injectorNode;
          });
    } else {
      // Agent/asset source: the source endpoint, from its frozen source attributes. If it is also a
      // target (a pivot chain), the ASSET pass overwrites it with the richer target snapshot; if it
      // is only ever a source, these frozen values are all it has, so the node is not a bare id.
      nodes.computeIfAbsent(
          id,
          key -> {
            AttackPathNodeDTO sourceEndpoint = new AttackPathNodeDTO();
            sourceEndpoint.setId(key);
            sourceEndpoint.setType(TYPE_ASSET);
            // A TEAM source (a team's persons hang off it, injector -> team -> persons) carries its
            // kind so the front renders the team icon rather than an endpoint; a plain agent/asset
            // source stays ENDPOINT (null).
            sourceEndpoint.setEntityKind("TEAM".equals(e.sourceKind()) ? "TEAM" : null);
            sourceEndpoint.setRef(e.sourceAssetId());
            sourceEndpoint.setHostname(e.sourceHostname());
            sourceEndpoint.setIp(e.sourceIp());
            sourceEndpoint.setPlatform(e.sourcePlatform());
            sourceEndpoint.setLabel(
                e.sourceHostname() != null ? e.sourceHostname() : e.sourceAssetId());
            return sourceEndpoint;
          });
    }
    return id;
  }

  /**
   * The real entity an ASSET-typed target node stands for, from its frozen target kind. ASSET /
   * DISCOVERED endpoints stay ENDPOINT (null, the default) so existing graphs are untouched; a TEAM
   * / PERSON / ASSET_GROUP target (a human-in-the-loop step) carries its kind so the front picks
   * the right icon and nests a team's persons.
   */
  private static String entityKindFor(String targetKind) {
    return switch (targetKind == null ? "" : targetKind) {
      case "TEAM", "PERSON", "ASSET_GROUP" -> targetKind;
      default -> null;
    };
  }

  private AttackPathNodeDTO assetNode(
      String id, String targetKey, List<AttackPathExecutionRow> executions) {
    AttackPathExecutionRow representative =
        executions.stream()
            .max(Comparator.comparing(AttackPathExecutionRow::executedAt, nullsFirst()))
            .orElse(executions.get(0));
    AttackPathNodeDTO node = new AttackPathNodeDTO();
    node.setId(id);
    node.setType(TYPE_ASSET);
    node.setEntityKind(entityKindFor(representative.targetKind()));
    node.setRef(targetKey);
    node.setHostname(representative.targetHostname());
    node.setIp(representative.targetIp());
    node.setPlatform(representative.targetPlatform());
    node.setLabel(
        representative.targetHostname() != null && !representative.targetHostname().isBlank()
            ? representative.targetHostname()
            : targetKey);
    // Sorted rather than left in row order: the rebuild reads its rows without an ORDER BY, so row
    // order is not a stable property of the graph, and the delta recomputes this same list from its
    // own grouped read (see AttackPathDeltaService#recomputeAggregates).
    node.setAgents(
        executions.stream()
            .map(AttackPathExecutionRow::agentName)
            .filter(Objects::nonNull)
            .distinct()
            .sorted()
            .toList());
    node.setStatus(endpointColour(executions));
    return node;
  }

  /**
   * The severity of one execution, combining prevention, detection and logging: GREEN if it was
   * prevented (blocked), else ORANGE if it was detected but not prevented (seen but got through),
   * else YELLOW if it was only logged (recorded, but no alert), else RED (no trace at all, the
   * worst).
   */
  static String severity(String preventionStatus, String detectionStatus, String loggingStatus) {
    if (PREVENTED.equals(preventionStatus)) {
      return GREEN;
    }
    if (DETECTED.equals(detectionStatus)) {
      return ORANGE;
    }
    if (LOGGED.equals(loggingStatus)) {
      return YELLOW;
    }
    return RED;
  }

  private static int severityRank(String colour) {
    if (RED.equals(colour)) {
      return 3;
    }
    if (YELLOW.equals(colour)) {
      return 2;
    }
    return ORANGE.equals(colour) ? 1 : 0;
  }

  /**
   * An endpoint takes the worst-case severity of the executions targeting it (RED > YELLOW > ORANGE
   * > GREEN).
   */
  private String endpointColour(List<AttackPathExecutionRow> executions) {
    String worst = GREEN;
    for (AttackPathExecutionRow e : executions) {
      String s = severity(e.preventionStatus(), e.detectionStatus(), e.loggingStatus());
      if (severityRank(s) > severityRank(worst)) {
        worst = s;
      }
      if (RED.equals(worst)) {
        return RED;
      }
    }
    return worst;
  }

  /**
   * Sets the kill-chain fields ({@code dependsOn} + {@code consumedFindingKeys}) on each execution
   * feed node, resolved once per distinct step template from its conditions in a single batched
   * read. Full mode only; a step with no conditions or an execution with no step template is left
   * untouched (the fields stay null and are omitted from the JSON).
   */
  private void applyKillChain(
      List<AttackPathExecutionRow> executions, Map<String, AttackPathNodeDTO> feedByExecutionId) {
    Set<String> stepTemplateIds =
        executions.stream()
            .map(AttackPathExecutionRow::stepTemplateId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    if (stepTemplateIds.isEmpty()) {
      return;
    }
    Map<String, AttackPathKillChainResolver.KillChainMeta> metaByStep = new HashMap<>();
    conditionRepository.findAllLinkedToStepIdIn(stepTemplateIds).stream()
        .collect(
            Collectors.groupingBy(
                StepConditionRow::stepTemplateId,
                Collectors.mapping(StepConditionRow::condition, Collectors.toList())))
        .forEach(
            (stepId, conditions) -> metaByStep.put(stepId, killChainResolver.resolve(conditions)));

    for (AttackPathExecutionRow e : executions) {
      AttackPathKillChainResolver.KillChainMeta meta =
          e.stepTemplateId() == null ? null : metaByStep.get(e.stepTemplateId());
      if (meta == null) {
        continue;
      }
      AttackPathNodeDTO node = feedByExecutionId.get(e.id());
      if (node == null) {
        continue;
      }
      if (!meta.dependsOn().isEmpty()) {
        node.setDependsOn(meta.dependsOn());
      }
      if (!meta.consumedFindingKeys().isEmpty()) {
        node.setConsumedFindingKeys(meta.consumedFindingKeys());
      }
    }
  }

  /**
   * Adds event-consumption dependencies to each consumer's {@code dependsOn}: when a step consumes
   * a finding key, the step templates of the executions that produced a matching finding (mirroring
   * the front matcher) are added, so the front places the consumer after its producer. A producer
   * counts only when its execution ran strictly before the consumer's — a finding is produced
   * before it is consumed, which also keeps {@code dependsOn} acyclic — and never the consumer's
   * own step. Resolved in memory from the executions and findings already read, so no extra query;
   * full mode only.
   */
  private void applyEventDependencies(
      List<AttackPathExecutionRow> executions,
      List<AttackPathFindingRow> findings,
      Map<String, AttackPathNodeDTO> feedByExecutionId) {
    if (findings.isEmpty()) {
      return;
    }
    Map<String, AttackPathExecutionRow> executionById = new HashMap<>();
    for (AttackPathExecutionRow e : executions) {
      executionById.putIfAbsent(e.id(), e);
    }
    // Findings indexed by presented type, so a consumed key scans only its reconciled type.
    Map<String, List<AttackPathFindingRow>> findingsByType = new HashMap<>();
    for (AttackPathFindingRow f : findings) {
      findingsByType.computeIfAbsent(f.type(), k -> new ArrayList<>()).add(f);
    }
    for (AttackPathExecutionRow consumer : executions) {
      AttackPathNodeDTO node = feedByExecutionId.get(consumer.id());
      if (node == null
          || node.getConsumedFindingKeys() == null
          || node.getConsumedFindingKeys().isEmpty()
          || consumer.executedAt() == null) {
        continue;
      }
      Set<String> producerSteps = new LinkedHashSet<>();
      List<ConsumedFindingKeyDTO> resolvedKeys = new ArrayList<>();
      for (ConsumedFindingKeyDTO key : node.getConsumedFindingKeys()) {
        // The finding-node ids this key matched (back-authoritative, spec 011): the front anchors
        // the
        // causal edge on these instead of re-matching.
        Set<String> matchedNodeIds = new LinkedHashSet<>();
        // A primitive key can be satisfied by its own type OR by a complex finding that carries it
        // as a sub-field (e.g. `port` by a `portscan`), so scan every candidate bucket, not just
        // the
        // reconciled one.
        for (String findingType : AttackPathKeyMatcher.candidateFindingTypes(key.keyType())) {
          for (AttackPathFindingRow f : findingsByType.getOrDefault(findingType, List.of())) {
            if (!AttackPathKeyMatcher.matches(f, key)) {
              continue;
            }
            AttackPathExecutionRow producer = executionById.get(f.executionId());
            if (producer != null
                && producer.stepTemplateId() != null
                && producer.executedAt() != null
                && producer.executedAt().isBefore(consumer.executedAt())
                && !producer.stepTemplateId().equals(consumer.stepTemplateId())) {
              producerSteps.add(producer.stepTemplateId());
              matchedNodeIds.add(AttackPathIds.findingNode(f.type(), f.value()));
            }
          }
        }
        resolvedKeys.add(
            matchedNodeIds.isEmpty()
                ? key
                : key.withMatchedFindingIds(List.copyOf(matchedNodeIds)));
      }
      node.setConsumedFindingKeys(resolvedKeys);
      if (!producerSteps.isEmpty()) {
        List<String> dependsOn =
            new ArrayList<>(node.getDependsOn() == null ? List.of() : node.getDependsOn());
        for (String s : producerSteps) {
          if (!dependsOn.contains(s)) {
            dependsOn.add(s);
          }
        }
        node.setDependsOn(dependsOn);
      }
    }
  }

  /**
   * Re-resolves the event dependencies of a DELTA's consumer executions against every finding their
   * keys could match, instead of only the ones in the batch.
   *
   * <p>{@link #applyEventDependencies} is an in-memory match over the rows of one pass, which is
   * exact for a snapshot (it holds the whole graph) and structurally wrong for a delta: a consumed
   * key matches findings produced by an EARLIER bump, so a batch carrying a new consuming execution
   * carries none of them. The keys came back with no {@code matchedFindingIds} at all, and since
   * the front anchors its causal edges on that field (#7038) rather than re-matching, the
   * finding→action link only appeared after a reload — the same class of gap as an endpoint's
   * colour, and fixed the same way this service fixes those: recompute what a subset cannot know,
   * over the rows that actually determine it.
   *
   * <p>Two reads, and only on the ticks where a consuming execution lands: the findings of the
   * candidate types, then their producers. The producers are needed for the ordering rule (a
   * producer counts only if it ran before the consumer) but deliberately do NOT join the delta's
   * node set — they are handed to the matcher alone, so the entities shipped stay exactly what
   * changed.
   */
  void recomputeEventDependencies(
      String simulationId,
      List<AttackPathExecutionRow> batchExecutions,
      List<AttackPathNodeDTO> feedNodes) {
    Set<String> candidateTypes = new LinkedHashSet<>();
    // The matcher indexes consumers by raw execution id, which the feed node carries on `ref` (its
    // own id is the map node id).
    Map<String, AttackPathNodeDTO> byExecutionId = new LinkedHashMap<>();
    for (AttackPathNodeDTO node : feedNodes) {
      if (node.getConsumedFindingKeys() == null
          || node.getConsumedFindingKeys().isEmpty()
          || node.getRef() == null) {
        continue;
      }
      byExecutionId.put(node.getRef(), node);
      node.getConsumedFindingKeys()
          .forEach(
              key ->
                  candidateTypes.addAll(AttackPathKeyMatcher.candidateFindingTypes(key.keyType())));
    }
    if (candidateTypes.isEmpty()) {
      return; // no consuming step in this batch: nothing to resolve, and no read paid for it
    }
    List<AttackPathFindingRow> candidates =
        findingRepository.findGraphRowsByTypes(simulationId, candidateTypes);
    if (candidates.isEmpty()) {
      return;
    }
    Set<String> present = new HashSet<>();
    batchExecutions.forEach(e -> present.add(e.id()));
    Set<String> producerIds = new LinkedHashSet<>();
    candidates.forEach(
        f -> {
          if (f.executionId() != null && !present.contains(f.executionId())) {
            producerIds.add(f.executionId());
          }
        });
    List<AttackPathExecutionRow> forMatching = new ArrayList<>(batchExecutions);
    if (!producerIds.isEmpty()) {
      forMatching.addAll(executionRepository.findGraphRowsByIds(simulationId, producerIds));
    }
    applyEventDependencies(forMatching, candidates, byExecutionId);
  }

  /**
   * Resolves each execution's injector-contract name (e.g. "NMAP SYN Scan") from its contract
   * external id and sets it on the execution feed node, so the front can name WHAT was launched on
   * the inject→endpoint edge. Batched over the DISTINCT external ids (a run uses a handful of
   * contracts, not one per execution), so this is a few reads regardless of the execution count.
   * No-op when no execution carries a contract. Returns the resolved {@code externalId → name} map
   * so the injector node labels can reuse it without a second read.
   */
  private Map<String, String> applyContractNames(
      List<AttackPathExecutionRow> executions,
      Map<String, AttackPathNodeDTO> feedByExecutionId,
      String tenantId) {
    Set<String> externalIds =
        executions.stream()
            .map(AttackPathExecutionRow::contractExternalId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    if (externalIds.isEmpty()) {
      return Map.of();
    }
    Map<String, String> nameByExternalId = resolveContractNames(externalIds, tenantId);
    if (nameByExternalId.isEmpty()) {
      return nameByExternalId;
    }
    for (AttackPathExecutionRow e : executions) {
      String externalId = e.contractExternalId();
      if (externalId == null) {
        continue;
      }
      AttackPathNodeDTO node = feedByExecutionId.get(e.id());
      if (node != null) {
        node.setContractName(nameByExternalId.get(externalId));
      }
    }
    return nameByExternalId;
  }

  /**
   * Fills each feed node's inject reference and execution status ("did it actually run"), resolved
   * the same way the Result drawer's detail read resolves its {@code injectId}: from the durable
   * step the frozen row is keyed by, since the row itself only stores a step id.
   *
   * <p>Two queries for the whole set, not two per row: the client used to fetch the detail row of
   * every visible execution just to learn its injectId, then that inject's status, so a list of ten
   * executions cost twenty sequential round-trips and rendered no status for a second or two.
   *
   * <p>A row with no resolvable inject, or an inject with no status row yet (a run in flight),
   * simply keeps a null status — the front renders nothing rather than guessing.
   */
  private void applyExecutionStatuses(
      List<AttackPathExecutionRow> executions, Map<String, AttackPathNodeDTO> feedByExecutionId) {
    Set<String> stepIds =
        executions.stream()
            .map(AttackPathExecutionRow::stepId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    if (stepIds.isEmpty()) {
      return;
    }
    Map<String, String> injectIdByStepId = injectIdsByStepIds(stepIds);
    Map<String, ExecutionStatus> statusByInjectId =
        visibleStatusesByInjectIds(injectIdByStepId.values());
    for (AttackPathExecutionRow e : executions) {
      AttackPathNodeDTO node = feedByExecutionId.get(e.id());
      if (node == null) {
        continue;
      }
      node.setPayloadId(e.payloadId());
      String injectId = e.stepId() == null ? null : injectIdByStepId.get(e.stepId());
      if (injectId == null) {
        continue;
      }
      node.setInjectId(injectId);
      ExecutionStatus status = statusByInjectId.get(injectId);
      node.setExecutionStatus(status == null ? null : status.name());
    }
  }

  /** The inject each step instance ran, in one read; a step with no inject yet is absent. */
  Map<String, String> injectIdsByStepIds(Set<String> stepIds) {
    Map<String, String> injectIdByStepId = new HashMap<>();
    for (Object[] row : stepRepository.findInjectIdsByStepIds(stepIds)) {
      if (row[0] instanceof String stepId && row[1] instanceof String injectId) {
        injectIdByStepId.put(stepId, injectId);
      }
    }
    return injectIdByStepId;
  }

  /**
   * The status of each inject as the reader sees it: the stored status is over every agent, the
   * reader's only over the agents it can see. An inject with no status row yet is absent.
   */
  Map<String, ExecutionStatus> visibleStatusesByInjectIds(Collection<String> injectIds) {
    return injectVisibleStatusService.visibleStatuses(storedStatusesByInjectIds(injectIds));
  }

  /**
   * The injects, among those given, whose global traces the reader sees: a command line rebuilt
   * from them names every target, so a reader missing one must not get it.
   */
  Set<String> injectIdsShowingGlobalTraces(Collection<String> injectIds) {
    if (injectIds.isEmpty()) {
      return Set.of();
    }
    Set<String> throughAgents =
        new HashSet<>(injectStatusRepository.findThroughAgentInjectIds(new HashSet<>(injectIds)));
    return injectVisibleStatusService
        .visibleStatusesWithGlobalTraces(storedStatusesByInjectIds(injectIds), throughAgents)
        .entrySet()
        .stream()
        .filter(entry -> entry.getValue().showsGlobalTraces())
        .map(Map.Entry::getKey)
        .collect(Collectors.toSet());
  }

  private Map<String, StoredStatus> storedStatusesByInjectIds(Collection<String> injectIds) {
    Map<String, StoredStatus> storedByInjectId = new HashMap<>();
    if (!injectIds.isEmpty()) {
      for (Object[] row :
          injectStatusRepository.findStatusNamesAndExpectedAgentCountsByInjectIds(
              new HashSet<>(injectIds))) {
        if (row[0] instanceof String injectId && row[1] instanceof ExecutionStatus status) {
          storedByInjectId.put(injectId, new StoredStatus(status, (Integer) row[2]));
        }
      }
    }
    return storedByInjectId;
  }

  /**
   * Resolves each feed node's payload icon metadata (payload type + collector type name) from its
   * frozen payload id, in ONE batched read for the whole feed. An agent-executed action's
   * injectorType is always the implant, so without this the map can only draw the generic agent
   * icon; the collector type name (e.g. openaev_netexec) is what the catalog icon is keyed by. Rows
   * with no payload (network executions) or a deleted payload simply keep null fields.
   */
  private void applyPayloadIconMetadata(
      List<AttackPathExecutionRow> executions, Map<String, AttackPathNodeDTO> feedByExecutionId) {
    Set<String> payloadIds =
        executions.stream()
            .map(AttackPathExecutionRow::payloadId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    if (payloadIds.isEmpty()) {
      return;
    }
    Map<String, String> typeByPayload = new HashMap<>();
    Map<String, String> collectorTypeByPayload = new HashMap<>();
    for (Object[] row : payloadRepository.findIconMetadataByIds(payloadIds)) {
      if (row[0] instanceof String payloadId) {
        if (row[1] instanceof String payloadType) {
          typeByPayload.put(payloadId, payloadType);
        }
        if (row[2] instanceof String collectorType) {
          collectorTypeByPayload.put(payloadId, collectorType);
        }
      }
    }
    for (AttackPathExecutionRow e : executions) {
      AttackPathNodeDTO node = feedByExecutionId.get(e.id());
      if (node == null || e.payloadId() == null) {
        continue;
      }
      node.setPayloadType(typeByPayload.get(e.payloadId()));
      node.setPayloadCollectorType(collectorTypeByPayload.get(e.payloadId()));
    }
  }

  /** The distinct contract external ids of a set of execution rows (the feed's technique keys). */
  private static Set<String> feedContractIds(List<AttackPathExecutionRow> executions) {
    return executions.stream()
        .map(AttackPathExecutionRow::contractExternalId)
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
  }

  /**
   * Sets each feed node's ATT&CK techniques from its own frozen contract, out of the
   * caller-supplied {@code patternsByContract} batch. An endpoint-local action promoted to its own
   * map node has no injector node to read techniques from (its source is the endpoint itself), so
   * the feed entry must carry them for the ACTION card to render the same technique chips as a real
   * injector node.
   */
  private void applyFeedAttackPatterns(
      List<AttackPathExecutionRow> executions,
      Map<String, AttackPathNodeDTO> feedByExecutionId,
      Map<String, List<AttackPathAttackPatternDTO>> patternsByContract) {
    if (patternsByContract.isEmpty()) {
      return;
    }
    for (AttackPathExecutionRow e : executions) {
      AttackPathNodeDTO node =
          e.contractExternalId() == null ? null : feedByExecutionId.get(e.id());
      if (node == null) {
        continue;
      }
      List<AttackPathAttackPatternDTO> patterns = patternsByContract.get(e.contractExternalId());
      if (patterns != null && !patterns.isEmpty()) {
        node.setAttackPatterns(new ArrayList<>(patterns));
      }
    }
  }

  /**
   * Labels each per-contract injector node with its contract's name, so two nodes of the same
   * injector are distinguishable on the map. Reuses the names already resolved for the feed nodes,
   * so no extra query; a node whose contract name did not resolve keeps its injector-name label.
   */
  private void applyInjectorNodeLabels(
      Map<String, AttackPathNodeDTO> nodes,
      Map<String, Set<String>> contractsByInjectorNode,
      Map<String, String> nameByExternalId) {
    contractsByInjectorNode.forEach(
        (nodeId, contractIds) -> {
          AttackPathNodeDTO node = nodes.get(nodeId);
          if (node == null) {
            return;
          }
          // A per-contract injector node maps to exactly one contract.
          contractIds.stream()
              .map(nameByExternalId::get)
              .filter(Objects::nonNull)
              .findFirst()
              .ifPresent(node::setLabel);
        });
  }

  /** An asset's name and business criticality; the criticality may be null. */
  record AssetLabel(String name, String criticality) {}

  /** Each asset the reader can see, without loading it. */
  Map<String, AssetLabel> assetLabels(Set<String> assetIds) {
    if (assetIds.isEmpty()) {
      return Map.of();
    }
    Map<String, AssetLabel> assets = new HashMap<>();
    for (Object[] row : assetRepository.findCriticalityNameAndSeenIpByIds(assetIds)) {
      assets.put(
          (String) row[0],
          new AssetLabel((String) row[2], row[1] == null ? null : row[1].toString()));
    }
    return assets;
  }

  /**
   * The detection remediations frozen at run time for each step, as one line per security platform
   * ({@code platform: rule}), in two reads for all the steps.
   */
  Map<String, String> remediationNotesByStepIds(Set<String> stepIds) {
    if (stepIds.isEmpty()) {
      return Map.of();
    }
    List<AttackPathExecutionRemediation> snapshots =
        executionRemediationRepository.findByStepIdIn(stepIds);
    Set<String> platformIds =
        snapshots.stream()
            .map(AttackPathExecutionRemediation::getSecurityPlatformId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    Map<String, AssetLabel> platforms = assetLabels(platformIds);
    Map<String, List<String>> linesByStepId = new HashMap<>();
    for (AttackPathExecutionRemediation snapshot : snapshots) {
      AssetLabel platform = platforms.get(snapshot.getSecurityPlatformId());
      String line =
          platform == null ? snapshot.getValues() : platform.name() + ": " + snapshot.getValues();
      linesByStepId.computeIfAbsent(snapshot.getStepId(), k -> new ArrayList<>()).add(line);
    }
    Map<String, String> notes = new HashMap<>();
    linesByStepId.forEach((stepId, lines) -> notes.put(stepId, String.join("\n", lines)));
    return notes;
  }

  /**
   * Resolves the {@code externalId → contract name} map for a set of injector-contract external ids
   * in a single batched read. Shared by the feed-node contract names and the injector node labels
   * so neither pays for a second read, and constant in the number of contracts. The contracts are
   * the ones of {@code tenantId}, the simulation's tenant: an external id repeats across tenants.
   */
  Map<String, String> resolveContractNames(Set<String> externalIds, String tenantId) {
    if (externalIds.isEmpty()) {
      return Map.of();
    }
    Objects.requireNonNull(tenantId, "a graph that names contracts has execution rows");
    List<InjectorContract> contracts =
        injectorContractRepository.findAllByIdOrExternalIdInAndTenant(externalIds, tenantId);
    Map<String, String> nameByExternalId = new HashMap<>();
    for (String externalId : externalIds) {
      contracts.stream()
          .filter(c -> externalId.equals(c.getExternalId()) || externalId.equals(c.getId()))
          .findFirst()
          .map(c -> contractLabel(c.getLabels()))
          .filter(Objects::nonNull)
          .ifPresent(name -> nameByExternalId.put(externalId, name));
    }
    return nameByExternalId;
  }

  /**
   * Sets each endpoint (ASSET) node's business criticality from its backing asset, in one batched
   * read over the asset ids (endpoint node refs). Discovered endpoints (raw values, not asset ids)
   * simply match nothing and stay null. Feeds the chokepoint score (findings weighted by
   * criticality).
   */
  private void applyEndpointCriticality(Map<String, AttackPathNodeDTO> nodes) {
    Map<String, AttackPathNodeDTO> assetNodesByRef = new HashMap<>();
    for (AttackPathNodeDTO node : nodes.values()) {
      if (TYPE_ASSET.equals(node.getType()) && node.getRef() != null) {
        assetNodesByRef.put(node.getRef(), node);
      }
    }
    if (assetNodesByRef.isEmpty()) {
      return;
    }
    for (Object[] row :
        assetRepository.findCriticalityNameAndSeenIpByIds(assetNodesByRef.keySet())) {
      String assetId = (String) row[0];
      Object criticality = row[1];
      String name = (String) row[2];
      String seenIp = (String) row[3];
      AttackPathNodeDTO node = assetNodesByRef.get(assetId);
      if (node == null) {
        continue;
      }
      if (criticality != null) {
        node.setCriticality(criticality.toString());
      }
      // Prefer the asset's friendly name over the raw id fallback (an ASSET endpoint with no
      // hostname
      // otherwise reads as its uuid on the map and in the chokepoint list).
      if (name != null && !name.isBlank()) {
        node.setLabel(name);
      }
      // The seen (primary) IP, so the map node shows a single relevant IP rather than the frozen
      // full IP list. Null/blank leaves the node to fall back to its ip list on the front.
      if (seenIp != null && !seenIp.isBlank()) {
        node.setSeenIp(seenIp);
      }
    }
  }

  /** The distinct findings of each endpoint, by finding type. */
  static Map<String, Map<String, Long>> findingCountsByEndpoint(
      List<AttackPathEndpointTypeCountRow> rows) {
    Map<String, Map<String, Long>> counts = new LinkedHashMap<>();
    for (AttackPathEndpointTypeCountRow row : rows) {
      counts
          .computeIfAbsent(row.endpointKey(), k -> new LinkedHashMap<>())
          .put(row.type(), row.distinctValues());
    }
    return counts;
  }

  /** The findings on an endpoint, all types together, times the weight of its criticality. */
  static long chokepointScore(Map<String, Long> findingCounts, String criticality) {
    long findings = findingCounts.values().stream().mapToLong(Long::longValue).sum();
    return findings * AssetCriticality.chokepointWeightOf(criticality);
  }

  /** Scores an endpoint node from its finding counts. A node with no finding counts gets none. */
  static void applyChokepointScore(AttackPathNodeDTO node) {
    if (!TYPE_ASSET.equals(node.getType()) || node.getFindingCounts() == null) {
      return;
    }
    node.setChokepointWeight(AssetCriticality.chokepointWeightOf(node.getCriticality()));
    node.setChokepointScore(chokepointScore(node.getFindingCounts(), node.getCriticality()));
  }

  /** The contract's display name from its locale labels: English if present, else any label. */
  private static String contractLabel(Map<String, String> labels) {
    if (labels == null || labels.isEmpty()) {
      return null;
    }
    String en = labels.get("en");
    return en != null ? en : labels.values().iterator().next();
  }

  private AttackPathNodeDTO executionFeedNode(AttackPathExecutionRow e) {
    AttackPathNodeDTO node = new AttackPathNodeDTO();
    node.setId(AttackPathIds.executionNode(e.id(), e.targetKey(), e.agentId()));
    node.setType(TYPE_EXECUTION);
    // The raw execution id, so a findings drawer item can match and highlight its producing
    // executions in the feed (cross-focus); the map node id above is not the raw id.
    node.setRef(e.id());
    node.setLabel(e.payloadName());
    node.setStatus(severity(e.preventionStatus(), e.detectionStatus(), e.loggingStatus()));
    node.setPayloadName(e.payloadName());
    node.setExecutedAt(e.executedAt() == null ? null : e.executedAt().toString());
    node.setAgentName(e.agentName());
    node.setPrivilege(e.agentPrivilege());
    node.setStepTemplateId(e.stepTemplateId());
    // The injector type frozen on the row (the implant for an agent-executed payload), so a feed
    // entry promoted to its own ACTION node on the map can at least fall back to the injector icon.
    node.setInjectorType(e.injectorType());
    return node;
  }

  private AttackPathNodeDTO findingTypeNode(String id, String type, String assetNodeId) {
    AttackPathNodeDTO node = new AttackPathNodeDTO();
    node.setId(id);
    node.setType(TYPE_FINDING_TYPE);
    node.setLabel(type);
    node.setTypeFindings(type);
    node.setAssetNodeId(assetNodeId);
    return node;
  }

  /**
   * The graph node of a single finding. The value of a sensitive type is masked here, at the only
   * place finding nodes are built, so no graph payload ever carries a secret in the clear - the
   * front used to mask on render, which any network inspection defeated. The node id is masked
   * separately by {@link AttackPathIds#findingNode} (it hashes the value), since an id encoding the
   * raw value would leak just as much.
   */
  private AttackPathNodeDTO findingNode(
      String id, String type, String rawValue, String typeNodeId, String assetNodeId) {
    String value = SensitiveValueMaskingUtils.maskIfNeeded(type, rawValue);
    AttackPathNodeDTO node = new AttackPathNodeDTO();
    node.setId(id);
    node.setType(TYPE_FINDING);
    node.setLabel(value);
    node.setValue(value);
    node.setTypeFindings(type);
    node.setFindingsTypeNodeId(typeNodeId);
    node.setAssetNodeId(assetNodeId);
    // Default to output-only; a real finding among the node's producers flips it to true (OR).
    node.setIsFinding(false);
    return node;
  }

  private static AttackPathFindingVerdictsDTO toVerdictsDto(AttackPathFindingVerdicts.Verdicts v) {
    return new AttackPathFindingVerdictsDTO(
        v.prevention().label, v.detection().label, v.vulnerability().label, v.logging().label);
  }

  private AttackPathNodeDTO node(String id, String type, String label) {
    AttackPathNodeDTO node = new AttackPathNodeDTO();
    node.setId(id);
    node.setType(type);
    node.setLabel(label);
    return node;
  }

  private AttackPathEdges executionEdge(String id, String sourceNodeId, String targetNodeId) {
    AttackPathEdges edge = plainEdge(id, sourceNodeId, targetNodeId, EDGE_EXECUTIONS);
    edge.setCount(0);
    return edge;
  }

  private AttackPathEdges plainEdge(String id, String source, String target, String type) {
    AttackPathEdges edge = new AttackPathEdges();
    edge.setEdgeId(id);
    edge.setEdgeSourceId(source);
    edge.setEdgeTargetId(target);
    edge.setType(type);
    edge.setCount(1);
    return edge;
  }

  private static Comparator<Instant> nullsFirst() {
    return Comparator.nullsFirst(Comparator.naturalOrder());
  }
}
