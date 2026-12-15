package io.openaev.utils.mapper;

import static io.openaev.api.expectations.mapper.InjectExpectationMapper.toOutputs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.api.threat_arsenal.ThreatArsenalRemediationMapper;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationOutput;
import io.openaev.api.users.dto.UserSimple;
import io.openaev.database.model.*;
import io.openaev.healthcheck.dto.HealthCheck;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.rest.atomic_testing.form.*;
import io.openaev.rest.document.form.RelatedEntityOutput;
import io.openaev.rest.inject.output.InjectOutput;
import io.openaev.rest.inject.output.InjectSimple;
import io.openaev.service.InjectVisibleStatusService;
import io.openaev.service.InjectVisibleStatusService.VisibleStatus;
import io.openaev.service.threat_arsenal.ThreatArsenalRemediationService;
import io.openaev.utils.ExecutionTraceUtils;
import io.openaev.utils.InjectExpectationResultUtils;
import io.openaev.utils.InjectUtils;
import io.openaev.utils.TargetType;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Component;

/**
 * Mapper component for converting Inject entities to various output DTOs.
 *
 * <p>Provides comprehensive mapping methods for transforming inject domain objects into API
 * response objects, including result overviews, simple representations, and target mappings.
 *
 * @see io.openaev.database.model.Inject
 * @see io.openaev.rest.inject.output.InjectOutput
 */
@Component
@RequiredArgsConstructor
public class InjectMapper {

  private final InjectStatusMapper injectStatusMapper;
  private final PayloadMapper payloadMapper;
  private final InjectExpectationMapper injectExpectationMapper;
  private final InjectUtils injectUtils;
  private final HealthCheckUtils healthCheckUtils;
  private final ObjectMapper mapper;
  private final InjectVisibleStatusService injectVisibleStatusService;
  private final ThreatArsenalRemediationService threatArsenalRemediationService;

  /**
   * Converts an inject to a result overview output containing full execution details.
   *
   * <p>Includes inject metadata, status, expectations, kill chain phases, and aggregated
   * expectation results by type.
   *
   * @param inject the inject to convert
   * @return the inject result overview output DTO
   */
  public InjectResultOverviewOutput toInjectResultOverviewOutput(Inject inject) {
    // --
    Optional<InjectorContract> injectorContract = inject.getInjectorContract();

    List<String> documentIds =
        inject.getDocuments().stream()
            .map(InjectDocument::getDocument)
            .map(Document::getId)
            .toList();

    // Use primary (top-level) expectations for score computation.
    // When no primary expectations match (e.g. only agent-level expectations exist),
    // fall back to all expectations to avoid losing scores in buildFallbackResults.
    List<BaseInjectExpectation> primaryExpectations = injectUtils.getPrimaryExpectations(inject);
    List<BaseInjectExpectation> expectationsForScoring =
        primaryExpectations.isEmpty()
            ? new ArrayList<>(inject.getExpectations())
            : primaryExpectations;
    List<HealthCheck> contentChecks = healthCheckUtils.runContentChecks(inject);

    return InjectResultOverviewOutput.builder()
        .id(inject.getId())
        .title(inject.getTitle())
        .description(inject.getDescription())
        .content(inject.getContent())
        .type(inject.getType())
        .tagIds(inject.getTags().stream().map(Tag::getId).toList())
        .documentIds(documentIds)
        .injectorContract(toInjectorContractOutput(injectorContract))
        .status(injectStatusMapper.toInjectStatusSimple(inject.getStatus()))
        .expectations(toInjectExpectationSimples(inject.getExpectations()))
        .killChainPhases(toKillChainPhasesSimples(inject.getKillChainPhases()))
        .tags(inject.getTags().stream().map(Tag::getId).collect(Collectors.toSet()))
        .expectationResultByTypes(
            injectExpectationMapper.extractExpectationResults(
                inject.getContent(),
                expectationsForScoring,
                InjectExpectationResultUtils::getScores))
        .isReady(contentChecks.isEmpty())
        .missingMandatoryFields(HealthCheckUtils.missingMandatoryFields(contentChecks))
        .updatedAt(inject.getUpdatedAt())
        .recurrence(inject.getRecurrence())
        .recurrenceStart(inject.getRecurrenceStart())
        .recurrenceEnd(inject.getRecurrenceEnd())
        .launchedBy(toUserSimple(inject.getLaunchedBy()))
        .scheduledBy(toUserSimple(inject.getScheduledBy()))
        .remediation(toRemediationOutput(injectorContract))
        .build();
  }

  private ThreatArsenalRemediationOutput toRemediationOutput(
      Optional<InjectorContract> injectorContract) {
    return injectorContract
        .flatMap(threatArsenalRemediationService::findVisibleForAction)
        .map(ThreatArsenalRemediationMapper::toOutput)
        .orElse(null);
  }

  private UserSimple toUserSimple(User user) {
    if (user == null) {
      return null;
    }
    return UserSimple.builder()
        .id(user.getId())
        .name(user.getNameOrEmail())
        .email(user.getEmail())
        .build();
  }

  // -- OBJECT[] to TARGETSIMPLE --

  /**
   * Converts raw database result arrays to target simple DTOs.
   *
   * @param targets the raw query results containing target data
   * @param type the type of targets being converted
   * @return list of target simple DTOs
   */
  public List<TargetSimple> toTargetSimple(List<Object[]> targets, TargetType type) {
    return targets.stream()
        .filter(Objects::nonNull)
        .map(target -> toTargetSimple(target, type))
        .toList();
  }

  /**
   * Converts a single raw database result array to a target simple DTO.
   *
   * @param target array containing [contextId, targetId, targetName] and, for asset rows,
   *     optionally [assetCategory, endpointPlatform] used client-side to pick the correct icon
   * @param type the type of target
   * @return the target simple DTO
   */
  public TargetSimple toTargetSimple(Object[] target, TargetType type) {
    return TargetSimple.builder()
        .id((String) target[1])
        .name((String) target[2])
        .type(type)
        .category(target.length > 3 ? (String) target[3] : null)
        .subtype(target.length > 4 ? (String) target[4] : null)
        .build();
  }

  // -- INJECTORCONTRACT to INJECTORCONTRACT SIMPLE --

  /**
   * Converts an optional injector contract to its output representation.
   *
   * @param injectorContract the optional injector contract
   * @return the injector contract output DTO, or null if not present
   */
  public AtomicInjectorContractOutput toInjectorContractOutput(
      Optional<InjectorContract> injectorContract) {
    return injectorContract
        .map(
            contract ->
                AtomicInjectorContractOutput.builder()
                    .id(contract.getId())
                    .content(contract.getContent())
                    .convertedContent(contract.getConvertedContent())
                    .platforms(contract.getPlatforms())
                    .domains(
                        contract.getDomains().stream()
                            .map(Domain::getId)
                            .collect(Collectors.toList()))
                    .payload(
                        payloadMapper.toPayloadSimple(Optional.ofNullable(contract.getPayload())))
                    .labels(contract.getLabels())
                    .build())
        .orElse(null);
  }

  // -- EXPECTATIONS to EXPECTATIONSIMPLE

  /**
   * Converts a list of inject expectations to simplified DTOs.
   *
   * @param expectations the expectations to convert
   * @return list of simplified expectation DTOs
   */
  public List<InjectExpectationSimple> toInjectExpectationSimples(
      List<BaseInjectExpectation> expectations) {
    return expectations.stream().filter(Objects::nonNull).map(this::toExpectationSimple).toList();
  }

  private InjectExpectationSimple toExpectationSimple(BaseInjectExpectation expectation) {
    return InjectExpectationSimple.builder()
        .id(expectation.getId())
        .name(expectation.getName())
        .build();
  }

  // -- KILLCHAINPHASES to KILLCHAINPHASESSIMPLE

  /**
   * Converts a list of kill chain phases to simplified DTOs.
   *
   * @param killChainPhases the kill chain phases to convert
   * @return list of simplified kill chain phase DTOs
   */
  public List<KillChainPhaseSimple> toKillChainPhasesSimples(List<KillChainPhase> killChainPhases) {
    return killChainPhases.stream()
        .filter(Objects::nonNull)
        .map(this::toKillChainPhasesSimple)
        .toList();
  }

  private KillChainPhaseSimple toKillChainPhasesSimple(KillChainPhase killChainPhase) {
    return KillChainPhaseSimple.builder()
        .id(killChainPhase.getId())
        .name(killChainPhase.getName())
        .build();
  }

  /**
   * Converts an inject to a simplified representation.
   *
   * @param inject the inject to convert
   * @return the simplified inject DTO
   */
  public InjectSimple toInjectSimple(Inject inject) {
    return InjectSimple.builder().id(inject.getId()).title(inject.getTitle()).build();
  }

  /**
   * The JSON of an inject entity, as the endpoints that return {@code Inject} serialize it, but
   * with the status its reader sees ({@link InjectVisibleStatusService#visibleStatus}) instead of
   * the stored one, and without the global traces when the reader does not get them. The entity is
   * left untouched: a read path never changes a managed entity (#7092). With the MARKING preview
   * feature off, the JSON is the entity's own.
   *
   * <p>TODO: replace by smaller outputs on new endpoints, then deprecate the routes returning the
   * entity https://github.com/OpenAEV-Platform/openaev/issues/9439
   *
   * <p>Call it in the reader's transaction, whose marking scope hides the traces of the agents
   * above their clearance.
   */
  public ObjectNode toJsonWithVisibleStatus(Inject inject) {
    ObjectNode json = mapper.valueToTree(inject);
    inject
        .getStatus()
        .filter(status -> status.getName() != null)
        .ifPresent(
            status -> {
              if (json.get("inject_status") instanceof ObjectNode statusJson) {
                VisibleStatus visible = injectVisibleStatusService.visibleStatus(status);
                statusJson.put("status_name", visible.status().name());
                if (!visible.showsGlobalTraces()
                    && statusJson.get("status_traces") instanceof ArrayNode traces) {
                  ExecutionTraceUtils.removeGlobalTraces(traces);
                }
              }
            });
    return json;
  }

  /**
   * Converts a set of injects to related entity outputs.
   *
   * <p>Used for showing inject references in document or other entity contexts.
   *
   * @param injects the injects to convert
   * @return set of related entity output DTOs
   */
  public static Set<RelatedEntityOutput> toRelatedEntityOutputs(Set<Inject> injects) {
    return injects.stream()
        .map(inject -> toRelatedEntityOutput(inject))
        .collect(Collectors.toSet());
  }

  private static RelatedEntityOutput toRelatedEntityOutput(Inject inject) {
    return RelatedEntityOutput.builder().id(inject.getId()).name(inject.getTitle()).build();
  }

  /**
   * Creates an inject output DTO from individual components.
   *
   * <p>Assembles an inject output from raw data components, typically from database query results.
   * Calculates readiness based on contract requirements and target assignments.
   *
   * @param id the inject ID
   * @param title the inject title
   * @param enabled whether the inject is enabled
   * @param content the inject content as JSON
   * @param exercise the parent exercise ID
   * @param scenario the parent scenario ID
   * @param dependsDuration the duration dependency
   * @param injectorContract the injector contract
   * @param tags array of tag IDs
   * @param teams array of team IDs
   * @param assets array of asset IDs
   * @param assetGroups array of asset group IDs
   * @param injectType the inject type identifier
   * @param injectDependencies the inject dependencies if any
   * @param healthchecks the inject healthchecks
   * @return the assembled inject output DTO
   */
  public InjectOutput toInjectOutput(
      String id,
      String title,
      boolean enabled,
      ObjectNode content,
      Exercise exercise,
      Scenario scenario,
      List<InjectDependency> dependsOn,
      Long dependsDuration,
      InjectorContract injectorContract,
      Set<Tag> tags,
      List<Team> teams,
      List<Asset> assets,
      List<AssetGroup> assetGroups,
      String injectType,
      List<InjectDependency> injectDependencies,
      List<HealthCheck> healthchecks) {
    InjectOutput injectOutput = new InjectOutput();
    injectOutput.setId(id);
    injectOutput.setTitle(title);
    injectOutput.setEnabled(enabled);
    injectOutput.setContent(content);
    injectOutput.setExercise(exercise);
    injectOutput.setScenario(scenario);
    injectOutput.setDependsOn(dependsOn);
    injectOutput.setDependsDuration(dependsDuration);
    injectOutput.setInjectorContract(injectorContract);
    injectOutput.setTags(tags);
    injectOutput.setTeams(teams);
    injectOutput.setAssets(assets);
    injectOutput.setAssetGroups(assetGroups);
    injectOutput.setInjectType(injectType);
    injectOutput.setHealthchecks(healthchecks);
    injectOutput.setDependsOn(injectDependencies);
    return injectOutput;
  }

  /**
   * Must run inside the request's scoped transaction: the output holds the inject's tags, which are
   * loaded here, since the response is serialized after the commit where an isolated table reads
   * zero rows.
   */
  public InjectOutput toInjectOutput(Inject inject, List<HealthCheck> healthchecks) {
    Hibernate.initialize(inject.getTags());
    InjectorContract injectorContract = inject.getInjectorContract().orElse(null);
    String type = inject.getType();
    InjectOutput output =
        toInjectOutput(
            inject.getId(),
            inject.getTitle(),
            inject.isEnabled(),
            inject.getContent(),
            inject.getExercise(),
            inject.getScenario(),
            inject.getDependsOn(),
            inject.getDependsDuration(),
            injectorContract,
            inject.getTags(),
            inject.getTeams(),
            inject.getAssets(),
            inject.getAssetGroups(),
            type,
            inject.getDependsOn(),
            healthchecks);
    output.setSecretReferences(
        inject.getSecretReferences().stream().map(SecretReference::getId).toList());
    output.setExpectations(toOutputs(inject.getExpectations()));
    output.setUpdatedAt(inject.getUpdatedAt());
    return output;
  }
}
