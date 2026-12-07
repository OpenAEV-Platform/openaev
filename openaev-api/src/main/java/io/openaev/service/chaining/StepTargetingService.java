package io.openaev.service.chaining;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.database.model.Condition;
import io.openaev.database.model.ConditionType;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Step;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.utils.TargetType;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Classifies chaining steps by targeting axis from their serialized inject data.
 *
 * <p>The chaining engine distinguishes two step families:
 *
 * <ul>
 *   <li><b>Asset/IP-centric</b> (technical): payload injects, nmap, nuclei, ... They consume the
 *       scope's assets, asset groups and network targets.
 *   <li><b>Audience-centric</b> (tabletop): email, SMS, challenge, ... They consume teams and
 *       players.
 * </ul>
 *
 * <p>A step of neither family (an OSINT discovery from a seed domain, an HTTP call, ...) consumes
 * nothing from the scope: it is not asset-centric and does not target an audience.
 *
 * <p>This classification drives both the engine (scope fan-out and audience resolution in {@code
 * InjectExecutionStep}) and the payload-type-aware launch validation ({@code HealthCheckUtils}), so
 * it lives in a single service to keep the two in sync.
 */
@RequiredArgsConstructor
@Service
@Slf4j
public class StepTargetingService {

  /**
   * Contract field types that mean "this inject targets assets/IPs": the audience-picking widgets
   * on the inject form (asset, asset group, network target selector). Mirrors the frontend {@code
   * INJECTOR_HIDDEN_TYPES} used by the chaining Configure-action drawer.
   */
  private static final Set<String> ASSET_TARGET_FIELD_TYPES =
      Set.of(
          InjectorContract.CONTRACT_ELEMENT_CONTENT_TYPE_ASSET,
          InjectorContract.CONTRACT_ELEMENT_CONTENT_TYPE_ASSET_GROUP,
          "targeted-asset");

  /** Contract field key that drives network (IP/manual) targeting on external injectors. */
  private static final String TARGET_SELECTOR_FIELD_KEY = "target_selector";

  private static final String MANUAL_TARGET_SELECTOR = "manual";

  /** Contract field key of the manual targets, the one the per-target expansion writes. */
  private static final String MANUAL_TARGETS_FIELD_KEY = "targets";

  /**
   * Inject content keys through which a MAPPER condition can feed technical execution targets
   * (assets or raw IPs). A mapper writing anywhere else (command argument, email subject, ...)
   * enriches the inject content but provides no execution target.
   */
  private static final Set<String> TECHNICAL_TARGET_CONTENT_KEYS =
      Set.of(
          "targets",
          "targets_assets",
          InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_ASSETS,
          InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY_ASSET_GROUPS);

  /**
   * Inject content keys through which a MAPPER condition can feed an audience at execution time:
   * only the raw {@code recipients} addresses consumed by the email executor from the inject
   * content. The {@code teams} content key is deliberately NOT here: runtime mapping only writes
   * into {@code inject_content} and never populates the {@code Inject#teams} relation that
   * recipient resolution reads, so a team-field mapper is not an audience source until such an
   * execution path exists.
   */
  private static final Set<String> AUDIENCE_TARGET_CONTENT_KEYS = Set.of("recipients");

  private final InjectorContractService injectorContractService;
  private final ConditionService conditionService;
  private final ObjectMapper mapper;

  /**
   * Returns {@code true} if the step data contains a non-null payload inside its injector contract
   * ({@code inject_injector_contract.injector_contract_payload}).
   */
  public boolean hasPayload(Step step) {
    JsonObject contract = contractFromStepData(step);
    if (contract == null) {
      return false;
    }
    JsonElement payloadElement = contract.get("injector_contract_payload");
    if (payloadElement == null || payloadElement.isJsonNull() || !payloadElement.isJsonObject()) {
      return false;
    }
    JsonElement payloadType = payloadElement.getAsJsonObject().get("payload_type");
    return payloadType != null && !payloadType.isJsonNull();
  }

  /** How a step picks its targets. */
  public enum StepTargeting {
    ASSETS,
    AUDIENCE,
    NONE
  }

  /**
   * Classifies a step as asset/IP-centric (nmap, nuclei, payload injects, ...) versus
   * audience-centric (email, SMS, ...) from its serialized injector contract.
   *
   * <p>Payload injects always run on an endpoint, so they are asset-centric by definition.
   * Otherwise the contract fields are inspected the same way the frontend does: first from the
   * contract content snapshot baked into the step data, then from the live contract as a fallback.
   *
   * <p>When the contract cannot be resolved at all we fall back to {@code true} (asset-centric) to
   * preserve the historical scope-expansion behavior for existing chains.
   */
  public boolean isAssetCentric(Step step) {
    return hasPayload(step) || isAssetCentric(stepContract(step));
  }

  /** Classifies the step's targets, reading its contract once. */
  public StepTargeting classifyTargeting(Step step) {
    if (hasPayload(step)) {
      return StepTargeting.ASSETS;
    }
    InjectorContract contract = stepContract(step);
    if (isAssetCentric(contract)) {
      return StepTargeting.ASSETS;
    }
    return targetsAudience(contract) ? StepTargeting.AUDIENCE : StepTargeting.NONE;
  }

  private boolean isAssetCentric(InjectorContract contract) {
    return contract == null || supportsAssetTargeting(contract);
  }

  /** A team field targets an audience; content without a fields array keeps the audience check. */
  private boolean targetsAudience(InjectorContract contract) {
    JsonNode content = contract.getConvertedContent();
    if (content == null || !content.path(InjectorContract.CONTRACT_CONTENT_FIELDS).isArray()) {
      return true;
    }
    return injectorContractService.checkTargetSupport(contract, TargetType.TEAMS);
  }

  /**
   * Returns {@code true} when the injector contract exposes an asset / asset-group / network-target
   * field, i.e. the inject targets assets or raw IPs rather than an audience of teams.
   */
  public boolean supportsAssetTargeting(InjectorContract injectorContract) {
    if (injectorContract == null || injectorContract.getConvertedContent() == null) {
      return false;
    }
    JsonNode fields =
        injectorContract.getConvertedContent().get(InjectorContract.CONTRACT_CONTENT_FIELDS);
    if (fields == null || !fields.isArray()) {
      return false;
    }
    for (JsonNode field : fields) {
      String type = field.path(InjectorContract.CONTRACT_ELEMENT_CONTENT_TYPE).asText("");
      String key = field.path(InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY).asText("");
      if (ASSET_TARGET_FIELD_TYPES.contains(type) || TARGET_SELECTOR_FIELD_KEY.equals(key)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns {@code true} when the step data carries an explicitly configured audience: all-teams
   * mode or teams selected in the Configure-action drawer. Such steps do not need audience entries
   * in the workflow scope.
   */
  public boolean hasExplicitAudience(Step step) {
    JsonObject data = parseStepData(step);
    if (data == null) {
      return false;
    }
    return isAllTeams(data) || hasNonEmptyArray(data, "inject_teams");
  }

  /**
   * Returns {@code true} when the step data is in all-teams mode. In a chained workflow the inject
   * then targets the whole scope audience: its valid teams and individual players.
   */
  public boolean targetsAllTeams(Step step) {
    JsonObject data = parseStepData(step);
    return data != null && isAllTeams(data);
  }

  /**
   * Returns the IDs of the teams selected in the Configure-action drawer ({@code inject_teams}), or
   * an empty set when none is selected.
   */
  public Set<String> getExplicitAudienceTeamIds(Step step) {
    JsonObject data = parseStepData(step);
    if (data == null || !hasNonEmptyArray(data, "inject_teams")) {
      return Set.of();
    }
    Set<String> teamIds = new LinkedHashSet<>();
    for (JsonElement team : data.getAsJsonArray("inject_teams")) {
      if (team.isJsonPrimitive()) {
        teamIds.add(team.getAsString());
      }
    }
    return teamIds;
  }

  /**
   * Returns {@code true} when the step data carries explicitly configured technical targets:
   * assets, asset groups, or manual network targets in the inject content. Such steps do not need
   * technical entries in the workflow scope.
   */
  public boolean hasExplicitTechnicalTargets(Step step) {
    JsonObject data = parseStepData(step);
    if (data == null) {
      return false;
    }
    if (hasNonEmptyArray(data, "inject_assets") || hasNonEmptyArray(data, "inject_asset_groups")) {
      return true;
    }
    JsonElement content = data.get("inject_content");
    if (content == null || !content.isJsonObject()) {
      return false;
    }
    JsonObject contentObject = content.getAsJsonObject();
    JsonElement selector = contentObject.get(TARGET_SELECTOR_FIELD_KEY);
    JsonElement targets = contentObject.get("targets");
    return selector != null
        && selector.isJsonPrimitive()
        && "manual".equals(selector.getAsString())
        && targets != null
        && targets.isJsonPrimitive()
        && !targets.getAsString().isBlank();
  }

  /**
   * Returns {@code true} when the step has at least one MAPPER condition that feeds actual
   * execution targets for its axis (technical: assets / asset groups / manual targets; audience:
   * raw recipients) from upstream step outputs. A mapper filling a non-targeting field (command
   * argument, email subject or body, a team-typed field the runtime never resolves into {@code
   * Inject#teams}, ...) is not a substitute for the workflow scope: the step still has no execution
   * target of its own.
   *
   * <p>Conditions are looked up for the step itself and, when present, its template: batch mappers
   * are relinked to the READY step at expansion time while drawer-authored mappers stay on the
   * template.
   */
  public boolean hasTargetFeedingMapperConditions(Step step, boolean assetCentric) {
    Set<String> stepIds = new LinkedHashSet<>();
    if (step.getId() != null) {
      stepIds.add(step.getId());
    }
    if (step.getStepTemplate() != null && step.getStepTemplate().getId() != null) {
      stepIds.add(step.getStepTemplate().getId());
    }
    if (stepIds.isEmpty()) {
      return false;
    }
    List<Condition> conditions =
        conditionService.findAllConditionsByStepIds(stepIds).values().stream()
            .flatMap(List::stream)
            .toList();
    return hasTargetFeedingMapperConditions(step, conditions, assetCentric);
  }

  /**
   * Variant of {@link #hasTargetFeedingMapperConditions(Step, boolean)} operating on pre-fetched
   * conditions, so callers iterating over many steps (launch validation) can batch the condition
   * lookup with {@code ConditionService#findAllConditionsByStepIds} instead of querying per step.
   */
  public boolean hasTargetFeedingMapperConditions(
      Step step, List<Condition> conditions, boolean assetCentric) {
    if (conditions == null || conditions.isEmpty()) {
      return false;
    }
    return conditions.stream()
        .filter(condition -> ConditionType.MAPPER.equals(condition.getType()))
        .anyMatch(condition -> isTargetFeedingKey(step, condition.getKey(), assetCentric));
  }

  /**
   * Returns {@code true} when a mapper writing this content key feeds a technical target (assets,
   * asset groups or manual targets): the per-target expansion overrides such a value.
   */
  public boolean feedsTechnicalTarget(Step step, String contentKey) {
    return isTargetFeedingKey(step, contentKey, true);
  }

  /**
   * Returns {@code true} when the step is set to manual targets on a contract with no {@code
   * targets} field, such as a domain discovery reading its seed from {@code hostname}. The
   * per-target expansion only writes {@code targets} or switches the step to assets, so it can only
   * repeat or replace the configured seed: such a step runs once, as configured.
   */
  public boolean runsOnConfiguredSeed(Step step) {
    JsonObject data = parseStepData(step);
    JsonElement content = data != null ? data.get("inject_content") : null;
    if (content == null || !content.isJsonObject()) {
      return false;
    }
    JsonElement selector = content.getAsJsonObject().get(TARGET_SELECTOR_FIELD_KEY);
    if (selector != null && selector.isJsonArray() && selector.getAsJsonArray().size() == 1) {
      selector = selector.getAsJsonArray().get(0);
    }
    return selector != null
        && selector.isJsonPrimitive()
        && MANUAL_TARGET_SELECTOR.equals(selector.getAsString())
        && contractFieldTypeForKey(step, TARGET_SELECTOR_FIELD_KEY) != null
        && contractFieldTypeForKey(step, MANUAL_TARGETS_FIELD_KEY) == null;
  }

  /**
   * Returns {@code true} when a mapper destination content key provides execution targets for the
   * step's axis: a well-known targeting key, or - for technical steps - a contract field whose
   * declared type is an asset-targeting widget (asset / asset group / targeted-asset) in the
   * contract snapshot baked into the step data.
   *
   * <p>Team-typed contract fields are deliberately not target-feeding for the audience axis:
   * runtime mapping ({@code InjectExecutionStep#updateContentWithInputs}) only writes into the
   * inject content JSON and never resolves mapped team ids into the {@code Inject#teams} relation
   * that {@code resolveAudienceRecipients} reads, so treating them as an audience source would
   * suppress both the scope fallback and the missing-audience health check while the step executes
   * with zero recipients.
   */
  private boolean isTargetFeedingKey(Step step, String contentKey, boolean assetCentric) {
    if (contentKey == null || contentKey.isBlank()) {
      return false;
    }
    Set<String> directKeys =
        assetCentric ? TECHNICAL_TARGET_CONTENT_KEYS : AUDIENCE_TARGET_CONTENT_KEYS;
    if (directKeys.contains(contentKey)) {
      return true;
    }
    if (!assetCentric) {
      return false;
    }
    String fieldType = contractFieldTypeForKey(step, contentKey);
    return fieldType != null && ASSET_TARGET_FIELD_TYPES.contains(fieldType);
  }

  /**
   * Resolves the declared type of the contract field carrying the given key from the contract
   * content snapshot baked into the step data, or {@code null} when it cannot be resolved.
   */
  private String contractFieldTypeForKey(Step step, String key) {
    ObjectNode content = contractContentSnapshot(step);
    if (content == null) {
      return null;
    }
    for (JsonNode field : content.path(InjectorContract.CONTRACT_CONTENT_FIELDS)) {
      if (key.equals(field.path(InjectorContract.CONTRACT_ELEMENT_CONTENT_KEY).asText(""))) {
        return field.path(InjectorContract.CONTRACT_ELEMENT_CONTENT_TYPE).asText("");
      }
    }
    return null;
  }

  /**
   * The step's contract: the content snapshot baked into the step data, else the live contract, or
   * {@code null} when neither can be read.
   */
  private InjectorContract stepContract(Step step) {
    ObjectNode snapshot = contractContentSnapshot(step);
    if (snapshot != null) {
      InjectorContract contract = new InjectorContract();
      contract.setConvertedContent(snapshot);
      return contract;
    }
    String contractId = contractIdFromStepData(step);
    if (contractId == null) {
      return null;
    }
    try {
      // Resolved in the step's own tenant, not the ambient scope: a built-in contract id repeats
      // across tenants, and the caller's scope can legitimately span several.
      return injectorContractService.injectorContractInTenant(contractId, step.getTenant().getId());
    } catch (Exception e) {
      log.warn(
          "Failed to resolve injector contract {} while classifying step {}",
          contractId,
          step.getId());
      return null;
    }
  }

  /** The contract content snapshot baked into the step data, or {@code null} when unreadable. */
  private ObjectNode contractContentSnapshot(Step step) {
    JsonObject contract = contractFromStepData(step);
    if (contract == null) {
      return null;
    }
    JsonElement content = contract.get(InjectorContract.INJECTOR_CONTRACT_CONTENT);
    if (content == null || !content.isJsonPrimitive()) {
      return null;
    }
    try {
      return mapper.readTree(content.getAsString()) instanceof ObjectNode objectNode
          ? objectNode
          : null;
    } catch (JsonProcessingException e) {
      log.warn("Failed to parse contract content snapshot for step {}", step.getId());
      return null;
    }
  }

  /** Reads {@code inject_injector_contract.injector_contract_id} from serialized step data. */
  private String contractIdFromStepData(Step step) {
    JsonObject contract = contractFromStepData(step);
    if (contract == null) {
      return null;
    }
    JsonElement idElement = contract.get("injector_contract_id");
    return (idElement != null && idElement.isJsonPrimitive()) ? idElement.getAsString() : null;
  }

  /** Reads the serialized {@code inject_injector_contract} object from step data. */
  private JsonObject contractFromStepData(Step step) {
    JsonObject data = parseStepData(step);
    if (data == null) {
      return null;
    }
    JsonElement contractElement = data.get("inject_injector_contract");
    if (contractElement == null
        || contractElement.isJsonNull()
        || !contractElement.isJsonObject()) {
      return null;
    }
    return contractElement.getAsJsonObject();
  }

  private JsonObject parseStepData(Step step) {
    if (step.getData() == null) {
      return null;
    }
    try {
      JsonElement parsed = JsonParser.parseString(step.getData());
      return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
    } catch (Exception e) {
      log.warn("Failed to parse step data for step ID: {}", step.getId());
      return null;
    }
  }

  private boolean isAllTeams(JsonObject data) {
    JsonElement allTeams = data.get("inject_all_teams");
    return allTeams != null && allTeams.isJsonPrimitive() && allTeams.getAsBoolean();
  }

  private boolean hasNonEmptyArray(JsonObject data, String key) {
    JsonElement element = data.get(key);
    return element != null && element.isJsonArray() && !element.getAsJsonArray().isEmpty();
  }
}
