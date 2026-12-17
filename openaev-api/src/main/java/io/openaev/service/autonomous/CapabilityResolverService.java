package io.openaev.service.autonomous;

import static io.openaev.helper.StreamHelper.fromIterable;

import io.openaev.api.autonomous.dto.CapabilityQueryInput;
import io.openaev.api.autonomous.dto.CapabilityReport;
import io.openaev.api.autonomous.dto.CapabilityReport.ArsenalInventory;
import io.openaev.api.autonomous.dto.CapabilityReport.InstalledInjector;
import io.openaev.api.autonomous.dto.CapabilityResolution;
import io.openaev.api.autonomous.dto.CapabilityResolution.ResolvedContract;
import io.openaev.api.autonomous.dto.CapabilityResolution.SuggestedConnector;
import io.openaev.database.model.AgentStatus;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.CatalogConnector;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Injector;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.User;
import io.openaev.database.repository.AgentRepository;
import io.openaev.database.repository.CatalogConnectorRepository;
import io.openaev.database.repository.InjectorRepository;
import io.openaev.database.specification.CopyRanking;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.service.payload_approval.PayloadApprovalGate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Answers "can this platform do X, and if not, what should be installed?" for the autonomous
 * attack-path feature. It maps a requested technique (MITRE ATT&amp;CK external id) or desired
 * output/primitive type ({@link ContractOutputType}) onto the installed injector contracts that
 * satisfy it - {@code attackPatterns} for techniques, {@code getProviding()} for output types -
 * and, when nothing satisfies it, suggests marketplace connectors ({@link CatalogConnector}) an
 * operator could install to close the gap.
 *
 * <p>This is the substrate for two things: the operator UI's capability-gap strip on the run
 * creation / live view, and the orchestrator's {@code openaev_capability_gaps} MCP tool - so the AI
 * brain can decide, before attempting a technique, whether to execute it now, narrate a capability
 * gap, or (when authorized) craft a custom arsenal item on the fly.
 *
 * <p>Deliberately built against the typed output model (the primitive/complex type registry the
 * chaining engine is moving to, chaining issues #6536 / #6198), not against ad-hoc contract content
 * fields, so it stays correct as the engine's type model lands.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CapabilityResolverService {

  private final InjectorContractService injectorContractService;
  private final PayloadApprovalGate payloadApprovalGate;
  private final CatalogConnectorRepository catalogConnectorRepository;
  private final InjectorRepository injectorRepository;
  private final AgentRepository agentRepository;

  /**
   * External injectors must heartbeat (they bump {@code updatedAt} on registration/ping); we treat
   * one as active if it pinged within this window. Deliberately lenient (6h) so a slow-heartbeat
   * injector is never reported as "dead" and the orchestrator never tells the operator to restart a
   * healthy service. Built-in in-process injectors are always active regardless of this window.
   */
  private static final long INJECTOR_HEARTBEAT_STALE_MS = 6L * 60L * 60L * 1000L;

  /**
   * Keyword hints per capability, so a marketplace suggestion for a gap like "credentials" also
   * surfaces phishing / dumping connectors whose title never literally says "credentials". Best
   * effort only; the resolver still keyword-matches the raw token and label on top of these.
   */
  private static final Map<String, List<String>> CAPABILITY_KEYWORDS =
      Map.ofEntries(
          Map.entry("credentials", List.of("credential", "password", "phishing", "dump", "secret")),
          Map.entry("admin_username", List.of("credential", "privilege", "admin")),
          Map.entry("username", List.of("credential", "account", "enumeration")),
          Map.entry("port", List.of("scan", "port", "nmap", "discovery")),
          Map.entry("portscan", List.of("scan", "port", "nmap", "discovery")),
          Map.entry("cve", List.of("vulnerability", "scanner", "nuclei", "cve", "exploit")),
          Map.entry("vulnerability", List.of("vulnerability", "scanner", "nuclei", "exploit")),
          Map.entry("share", List.of("smb", "share", "file", "enumeration")),
          Map.entry("kerberoastable_account", List.of("kerberos", "active directory", "ad")),
          Map.entry("asreproastable_account", List.of("kerberos", "active directory", "ad")),
          Map.entry("password_policy", List.of("active directory", "ad", "policy")),
          Map.entry("computer", List.of("active directory", "ad", "enumeration")),
          Map.entry("group", List.of("active directory", "ad", "enumeration")),
          Map.entry("sid", List.of("active directory", "ad")),
          Map.entry("file", List.of("file", "exfil", "collection")),
          Map.entry("delegation", List.of("active directory", "ad", "delegation")),
          // Exploitation techniques (keyed by lowercased ATT&CK id) - the "detect -> exploit" gap
          // the orchestrator hits most. Without these, resolving T1190/T1210/T1505.003 returned "no
          // connector suggested" and the brain jumped straight to a broad assumption.
          Map.entry("t1190", List.of("exploit", "web", "http", "rce", "public-facing", "payload")),
          Map.entry("t1210", List.of("exploit", "remote service", "rce", "lateral", "payload")),
          Map.entry("t1505.003", List.of("web shell", "webshell", "shell", "backdoor", "http")),
          Map.entry("t1059", List.of("command", "shell", "execution", "payload")),
          Map.entry("t1203", List.of("exploit", "client", "payload")),
          Map.entry("t1211", List.of("exploit", "defense evasion", "payload")),
          Map.entry("exploit", List.of("exploit", "payload", "rce", "web", "http")),
          Map.entry("webshell", List.of("web shell", "webshell", "shell", "backdoor")),
          Map.entry("foothold", List.of("exploit", "web", "shell", "payload", "rce")));

  private static final int MAX_SUGGESTIONS = 5;

  /**
   * Resolves every technique and output type in the query against the installed threat arsenal.
   * Loads the tenant's contracts once and builds in-memory indexes; this is an on-demand advisory
   * call (run creation, capability-gap check), never a per-step hot path, so a single enumeration
   * is acceptable. Only the contracts the user may see through {@link
   * io.openaev.database.specification.InjectorContractSpecification#hasAccessToInjectorContract}
   * are resolved.
   */
  @Transactional(readOnly = true)
  public CapabilityReport resolve(User user, CapabilityQueryInput input) {

    Set<Endpoint.PLATFORM_TYPE> platformFilter = parsePlatforms(input.getPlatforms());
    ContractIndex index = buildIndex(user, platformFilter);

    List<CapabilityResolution> resolutions = new ArrayList<>();
    for (String technique : nonNull(input.getTechniques())) {
      String token = technique.trim();
      if (!token.isEmpty()) {
        resolutions.add(resolveTechnique(token, index));
      }
    }
    for (String outputType : nonNull(input.getOutputTypes())) {
      String token = outputType.trim();
      if (!token.isEmpty()) {
        resolutions.add(resolveOutputType(token, index));
      }
    }

    List<CapabilityResolution> gaps =
        resolutions.stream().filter(r -> !r.isSatisfied()).collect(Collectors.toList());
    return new CapabilityReport(
        resolutions, gaps, gaps.isEmpty() && !resolutions.isEmpty(), buildArsenalInventory());
  }

  // region arsenal / delivery substrate

  /**
   * Snapshots what the tenant can actually execute right now, so the orchestrator stops guessing
   * where a crafted payload runs. Two substrates matter for turning a proven web vulnerability into
   * a foothold: an active HTTP-request injector (raw web exploit payloads run from the platform)
   * and at least one live agent (Command payloads run on a host). When neither exists, the advice
   * tells the operator exactly what to enable/add instead of the orchestrator assuming a phantom
   * host.
   */
  private ArsenalInventory buildArsenalInventory() {
    long now = Instant.now().toEpochMilli();
    List<InstalledInjector> installed = new ArrayList<>();
    boolean httpDelivery = false;
    for (Injector injector : onePerId(fromIterable(injectorRepository.findAll()))) {
      boolean active = isInjectorActive(injector, now);
      installed.add(
          new InstalledInjector(
              injector.getType(), injector.getName(), active, injector.isPayloads()));
      if (active && isHttpDelivery(injector)) {
        httpDelivery = true;
      }
    }

    int activeAgents = (int) agentRepository.countByStatus(AgentStatus.ACTIVE);
    boolean commandDelivery = activeAgents > 0;

    return new ArsenalInventory(
        installed,
        httpDelivery,
        commandDelivery,
        activeAgents,
        buildDeliveryAdvice(httpDelivery, commandDelivery, activeAgents));
  }

  /** An injector id repeats in every tenant of the scope: the best-ranked copy stands for it. */
  private static List<Injector> onePerId(List<Injector> injectors) {
    Map<String, Injector> ranked = new LinkedHashMap<>();
    injectors.stream()
        .sorted(Comparator.comparing(Injector::getTenantId, CopyRanking.BY_TENANT_ID))
        .forEach(injector -> ranked.putIfAbsent(injector.getId(), injector));
    return new ArrayList<>(ranked.values());
  }

  private boolean isInjectorActive(Injector injector, long now) {
    // Built-in injectors run in-process (they never heartbeat), so they are always available.
    if (!injector.isExternal()) {
      return true;
    }
    Instant updated = injector.getUpdatedAt();
    return updated != null && (now - updated.toEpochMilli()) < INJECTOR_HEARTBEAT_STALE_MS;
  }

  /** An injector able to forge raw HTTP requests (the substrate for web exploit payloads). */
  private boolean isHttpDelivery(Injector injector) {
    String type = injector.getType();
    return type != null && type.toLowerCase(Locale.ROOT).contains("http");
  }

  private String buildDeliveryAdvice(boolean http, boolean command, int activeAgents) {
    if (http && command) {
      return "Delivery substrate ready: HTTP-request injector for web payloads, and "
          + activeAgents
          + " active agent(s) for Command payloads.";
    }
    if (http) {
      return "Web exploit payloads can run via the HTTP-request injector. No active agent, so a"
          + " Command action has no host - add an in-scope endpoint with an active agent before"
          + " crafting Command payloads.";
    }
    if (command) {
      return activeAgents
          + " active agent(s) can run Command payloads. No active HTTP-request injector - enable"
          + " the HTTP query injector to deliver raw web exploit payloads (SQLi, SSRF, path"
          + " traversal, auth bypass).";
    }
    return "No delivery substrate available: enable the HTTP query injector for web payloads and/or"
        + " add an in-scope endpoint with an active agent for Command payloads before crafting"
        + " custom arsenal actions.";
  }

  // endregion

  private static List<ResolvedContract> candidates(
      Map<String, Map<String, ResolvedContract>> index, String key) {
    return new ArrayList<>(index.getOrDefault(key, Map.of()).values());
  }

  private CapabilityResolution resolveTechnique(String externalId, ContractIndex index) {
    String key = externalId.toUpperCase(Locale.ROOT);
    List<ResolvedContract> matches = candidates(index.byTechnique, key);
    String label = index.techniqueNames.getOrDefault(key, externalId);
    return finalize(CapabilityResolution.Kind.TECHNIQUE, externalId, label, matches);
  }

  private CapabilityResolution resolveOutputType(String label, ContractIndex index) {
    String key = label.toLowerCase(Locale.ROOT);
    List<ResolvedContract> matches = candidates(index.byOutputType, key);
    return finalize(CapabilityResolution.Kind.OUTPUT_TYPE, key, key, matches);
  }

  private CapabilityResolution finalize(
      CapabilityResolution.Kind kind, String token, String label, List<ResolvedContract> matches) {
    boolean satisfied = !matches.isEmpty();
    List<SuggestedConnector> suggestions = satisfied ? List.of() : suggestConnectors(token, label);
    return new CapabilityResolution(kind, token, label, satisfied, matches, suggestions);
  }

  // region indexing

  /**
   * A built-in contract id repeats in every tenant of the request's scope, so the index keeps one
   * candidate per contract id for each technique and output type: the best-ranked copy that carries
   * the technique or the output type and runs on a requested platform ({@link CopyRanking}).
   */
  private ContractIndex buildIndex(User user, Set<Endpoint.PLATFORM_TYPE> platformFilter) {
    ContractIndex index = new ContractIndex();
    List<InjectorContract> ranked = new ArrayList<>(injectorContractService.findAllVisibleTo(user));
    ranked.sort(Comparator.comparing(c -> c.getTenant().getId(), CopyRanking.BY_TENANT_ID));
    for (InjectorContract contract : ranked) {
      // The orchestrator only gets actions that can run (approved payload version, or none)
      if (!payloadApprovalGate.isRunnable(contract.getPayload())) {
        continue;
      }
      ResolvedContract resolved = toResolved(contract);
      boolean onARequestedPlatform = runsOnARequestedPlatform(resolved, platformFilter);
      String id = contract.getId();
      for (AttackPattern pattern : contract.getAttackPatterns()) {
        String extId = pattern.getExternalId();
        if (extId == null || extId.isBlank()) {
          continue;
        }
        String key = extId.toUpperCase(Locale.ROOT);
        index.techniqueNames.putIfAbsent(
            key, pattern.getName() != null ? pattern.getName() : extId);
        if (onARequestedPlatform) {
          index
              .byTechnique
              .computeIfAbsent(key, k -> new LinkedHashMap<>())
              .putIfAbsent(id, resolved);
        }
      }
      if (!onARequestedPlatform) {
        continue;
      }
      for (ContractOutputType type : contract.getProviding()) {
        index
            .byOutputType
            .computeIfAbsent(type.getLabel().toLowerCase(Locale.ROOT), k -> new LinkedHashMap<>())
            .putIfAbsent(id, resolved);
      }
    }
    return index;
  }

  private ResolvedContract toResolved(InjectorContract contract) {
    List<String> platforms =
        contract.getPlatforms() == null
            ? List.of()
            : Arrays.stream(contract.getPlatforms())
                .filter(Objects::nonNull)
                .map(Enum::name)
                .collect(Collectors.toList());
    String label =
        contract.getLabels() != null
            ? contract
                .getLabels()
                .getOrDefault(
                    "en",
                    contract.getLabels().values().stream().findFirst().orElse(contract.getId()))
            : contract.getId();
    return new ResolvedContract(contract.getId(), label, contract.getInjectorType(), platforms);
  }

  // endregion

  // region marketplace suggestions

  /**
   * Suggests marketplace connectors that could close a capability gap. Matches the token, its
   * label, and any curated keyword hints against each connector's title, description and use cases.
   * Purely advisory: it never installs anything, it hands the operator the links to do so.
   */
  private List<SuggestedConnector> suggestConnectors(String token, String label) {
    List<String> needles = new ArrayList<>();
    needles.add(token.toLowerCase(Locale.ROOT));
    if (label != null) {
      needles.add(label.toLowerCase(Locale.ROOT));
    }
    needles.addAll(CAPABILITY_KEYWORDS.getOrDefault(token.toLowerCase(Locale.ROOT), List.of()));

    List<SuggestedConnector> matches = new ArrayList<>();
    for (CatalogConnector connector : catalogConnectorRepository.findAll()) {
      if (connector.getDeletedAt() != null) {
        continue;
      }
      if (matchesConnector(connector, needles)) {
        matches.add(
            new SuggestedConnector(
                connector.getId(),
                connector.getTitle(),
                connector.getSlug(),
                connector.getShortDescription(),
                connector.getLogoUrl(),
                connector.getSubscriptionLink(),
                connector.getSourceCode()));
      }
      if (matches.size() >= MAX_SUGGESTIONS) {
        break;
      }
    }
    return matches;
  }

  private boolean matchesConnector(CatalogConnector connector, List<String> needles) {
    StringBuilder haystack = new StringBuilder();
    append(haystack, connector.getTitle());
    append(haystack, connector.getShortDescription());
    append(haystack, connector.getDescription());
    if (connector.getUseCases() != null) {
      connector.getUseCases().forEach(useCase -> append(haystack, useCase));
    }
    String text = haystack.toString();
    return needles.stream().anyMatch(needle -> !needle.isBlank() && text.contains(needle));
  }

  private static void append(StringBuilder builder, String value) {
    if (value != null) {
      builder.append(value.toLowerCase(Locale.ROOT)).append(' ');
    }
  }

  // endregion

  // region helpers

  private Set<Endpoint.PLATFORM_TYPE> parsePlatforms(List<String> platforms) {
    if (platforms == null || platforms.isEmpty()) {
      return Set.of();
    }
    return platforms.stream()
        .filter(Objects::nonNull)
        .map(String::trim)
        .filter(p -> !p.isEmpty())
        .map(this::parsePlatform)
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
  }

  private Endpoint.PLATFORM_TYPE parsePlatform(String value) {
    try {
      return Endpoint.PLATFORM_TYPE.valueOf(value);
    } catch (IllegalArgumentException e) {
      log.debug("[Autonomous] Ignoring unknown platform filter value '{}'", value);
      return null;
    }
  }

  private static boolean runsOnARequestedPlatform(
      ResolvedContract contract, Set<Endpoint.PLATFORM_TYPE> platformFilter) {
    if (platformFilter.isEmpty() || contract.getPlatforms().isEmpty()) {
      return true;
    }
    return platformFilter.stream().map(Enum::name).anyMatch(contract.getPlatforms()::contains);
  }

  private static <T> List<T> nonNull(List<T> list) {
    return list == null ? List.of() : list;
  }

  /** In-memory indexes over the tenant's installed contracts, built once per resolve call. */
  private static final class ContractIndex {
    private final Map<String, Map<String, ResolvedContract>> byTechnique = new LinkedHashMap<>();
    private final Map<String, Map<String, ResolvedContract>> byOutputType = new LinkedHashMap<>();
    private final Map<String, String> techniqueNames = new LinkedHashMap<>();
  }

  // endregion
}
