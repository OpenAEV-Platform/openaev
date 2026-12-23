package io.openaev.utils.mapper;

import io.openaev.api.injector.dto.InjectorSimple;
import io.openaev.database.model.*;
import io.openaev.database.raw.RawFindingSource;
import io.openaev.rest.asset.endpoint.form.EndpointSimple;
import io.openaev.rest.asset_group.form.AssetGroupSimple;
import io.openaev.rest.atomic_testing.form.TargetSimple;
import io.openaev.rest.finding.form.*;
import io.openaev.rest.scenario.form.ScenarioSimple;
import io.openaev.service.AssetGroupService;
import io.openaev.utils.TargetType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@RequiredArgsConstructor
@Component
@Slf4j
public class FindingMapper {

  private static final Set<FindingSimpleDeprecatedAttribute> OCCURRENCE_CHAIN =
      EnumSet.of(
          FindingSimpleDeprecatedAttribute.INJECT,
          FindingSimpleDeprecatedAttribute.SIMULATION,
          FindingSimpleDeprecatedAttribute.SCENARIO);

  private final EndpointMapper endpointMapper;
  private final AssetGroupMapper assetGroupMapper;
  private final ExerciseMapper exerciseMapper;
  private final InjectMapper injectMapper;
  private final AssetGroupService assetGroupService;

  /**
   * The assets of a finding: the asset of its location. A finding has one location, so at most one
   * asset; a list is what the clients of the former output read.
   */
  private static List<Asset> assetsOf(Finding finding) {
    return Optional.ofNullable(finding.getAsset()).map(List::of).orElse(List.of());
  }

  /** The user of a finding's location, as a list for the clients of the former output. */
  private static List<User> usersOf(Finding finding) {
    return Optional.ofNullable(finding.getUser()).map(List::of).orElse(List.of());
  }

  /**
   * The asset groups of each asset of the findings, resolved once for all of them: the groups that
   * contain the asset, statically or through their dynamic filter. Never the groups an inject
   * targeted.
   */
  private Map<String, List<AssetGroup>> assetGroupsByAssetId(Collection<Finding> findings) {
    List<String> assetIds =
        findings.stream()
            .flatMap(finding -> assetsOf(finding).stream())
            .map(Asset::getId)
            .distinct()
            .toList();
    return assetGroupService.assetGroupsByAssetId(assetIds);
  }

  /** The sources of each finding, read in one query instead of through their occurrences. */
  private Map<String, List<InjectorSimple>> sourcesByFindingId(
      Map<String, List<RawFindingSource>> sourcesMap) {
    return sourcesMap.entrySet().stream()
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                entry -> entry.getValue().stream().map(FindingMapper::toInjectorSimple).toList()));
  }

  private static InjectorSimple toInjectorSimple(RawFindingSource source) {
    return InjectorSimple.builder()
        .id(source.getInjectorId())
        .name(source.getInjectorName())
        .type(source.getInjectorType())
        .build();
  }

  private Set<AssetGroupSimple> assetGroupsOf(
      Finding finding, Map<String, List<AssetGroup>> assetGroupsByAssetId) {
    return assetsOf(finding).stream()
        .flatMap(asset -> assetGroupsByAssetId.getOrDefault(asset.getId(), List.of()).stream())
        .collect(
            Collectors.toMap(
                AssetGroup::getId,
                Function.identity(),
                (first, second) -> first,
                LinkedHashMap::new))
        .values()
        .stream()
        .map(assetGroupMapper::toAssetGroupSimple)
        .collect(Collectors.toSet());
  }

  /**
   * Summary of a finding: its own first and last seen, the number of its occurrences and what it is
   * linked to. A finding is one row per (type, value, location), so nothing is aggregated across
   * other findings of the same value.
   */
  public FindingSummaryOutput toFindingSummaryOutput(Finding finding, long occurrencesCount) {
    return FindingSummaryOutput.builder()
        .id(finding.getId())
        .type(finding.getType())
        .value(finding.getValueDisplay())
        .firstSeen(firstSeenOf(finding))
        .lastSeen(lastSeenOf(finding))
        .occurrences(occurrencesCount)
        .assetsCount(assetsOf(finding).size())
        .teamsCount(finding.getTeams().size())
        .usersCount(usersOf(finding).size())
        .build();
  }

  /**
   * Single finding output for the CRUD endpoints. This is the only representation of a finding the
   * API returns. Its value is the displayed value ({@link Finding#getValueDisplay()}), never the
   * cleartext, so a secret value never leaves the platform.
   *
   * @param included the deprecated attributes to fill, null for all of them. The latest occurrence
   *     is read whatever it holds, as the inject id comes from it; the inject, its simulation and
   *     scenario, and the asset groups are only loaded when asked for.
   */
  public FindingOutput toFindingOutput(
      Finding finding, long occurrencesCount, Set<FindingOutputDeprecatedAttribute> included) {
    Set<FindingOutputDeprecatedAttribute> attributes =
        included == null ? EnumSet.allOf(FindingOutputDeprecatedAttribute.class) : included;
    Optional<FindingOccurrence> occurrence = latestOccurrence(finding);
    Optional<Inject> inject = occurrence.map(FindingOccurrence::getInject);
    Optional<Exercise> simulation =
        attributes.contains(FindingOutputDeprecatedAttribute.SIMULATION)
                || attributes.contains(FindingOutputDeprecatedAttribute.SCENARIO)
            ? inject.map(Inject::getExercise)
            : Optional.empty();
    return FindingOutput.builder()
        .id(finding.getId())
        .type(finding.getType())
        .value(finding.getValueDisplay())
        .name(finding.getName())
        .tags(finding.getTags().stream().map(Tag::getId).collect(Collectors.toSet()))
        .injectId(inject.map(Inject::getId).orElse(null))
        .creationDate(finding.getCreationDate())
        .updateDate(finding.getUpdateDate())
        .firstSeen(firstSeenOf(finding))
        .lastSeen(lastSeenOf(finding))
        .observation(finding.getObservation())
        .origin(finding.getOrigin())
        .status(finding.getStatus())
        .lastTested(finding.getLastTested())
        .statusInjectId(finding.getStatusInjectId())
        .retestInjectId(finding.getRetestInjectId())
        .occurrencesCount(occurrencesCount)
        .location(toLocation(finding.getLocation()))
        .deprecated(toDeprecatedFields(finding, occurrence, simulation, attributes))
        .build();
  }

  private FindingOutputDeprecatedFields toDeprecatedFields(
      Finding finding,
      Optional<FindingOccurrence> occurrence,
      Optional<Exercise> simulation,
      Set<FindingOutputDeprecatedAttribute> attributes) {
    return FindingOutputDeprecatedFields.builder()
        .field(
            attributes.contains(FindingOutputDeprecatedAttribute.FIELD)
                ? occurrence.map(FindingOccurrence::getField).orElse(null)
                : null)
        .simulation(
            attributes.contains(FindingOutputDeprecatedAttribute.SIMULATION)
                ? simulation.map(exerciseMapper::toExerciseSimple).orElse(null)
                : null)
        .scenario(
            attributes.contains(FindingOutputDeprecatedAttribute.SCENARIO)
                ? scenarioOf(simulation)
                : null)
        .assetGroups(
            attributes.contains(FindingOutputDeprecatedAttribute.ASSET_GROUPS)
                ? assetGroupsOf(finding, assetGroupsByAssetId(List.of(finding)))
                : null)
        .assets(
            attributes.contains(FindingOutputDeprecatedAttribute.ASSETS)
                ? assetsOf(finding).stream().map(Asset::getId).toList()
                : null)
        .teams(
            attributes.contains(FindingOutputDeprecatedAttribute.TEAMS)
                ? finding.getTeams().stream().map(Team::getId).toList()
                : null)
        .users(
            attributes.contains(FindingOutputDeprecatedAttribute.USERS)
                ? usersOf(finding).stream().map(User::getId).toList()
                : null)
        .build();
  }

  /** A search row with every deprecated attribute filled. */
  public FindingSimple toFindingSimple(
      Finding finding, Map<String, List<RawFindingSource>> sourcesMap) {
    return toFindingSimple(
        finding,
        EnumSet.allOf(FindingSimpleDeprecatedAttribute.class),
        assetGroupsByAssetId(List.of(finding)),
        sourcesByFindingId(sourcesMap),
        Map.of());
  }

  /**
   * A page of search rows, with the sources and the asset groups of all its findings resolved in
   * one go.
   *
   * @param included the deprecated attributes to fill, null for all of them. What is not named is
   *     not computed: no asset group lookup, no load of the assets, occurrences, teams or players.
   * @param cvssScores the CVSS score of each known CVE, keyed by tenant id then by upper-cased id
   */
  public Page<FindingSimple> toFindingSimplePage(
      Page<Finding> findings,
      Set<FindingSimpleDeprecatedAttribute> included,
      Map<String, List<RawFindingSource>> sourcesMap,
      Map<String, Map<String, BigDecimal>> cvssScores) {
    Set<FindingSimpleDeprecatedAttribute> attributes =
        included == null ? EnumSet.allOf(FindingSimpleDeprecatedAttribute.class) : included;
    Map<String, List<AssetGroup>> assetGroupsByAssetId =
        attributes.contains(FindingSimpleDeprecatedAttribute.ASSET_GROUPS)
            ? assetGroupsByAssetId(findings.getContent())
            : Map.of();
    Map<String, List<InjectorSimple>> sourcesByFindingId = sourcesByFindingId(sourcesMap);
    return findings.map(
        finding ->
            toFindingSimple(
                finding, attributes, assetGroupsByAssetId, sourcesByFindingId, cvssScores));
  }

  private FindingSimple toFindingSimple(
      Finding finding,
      Set<FindingSimpleDeprecatedAttribute> attributes,
      Map<String, List<AssetGroup>> assetGroupsByAssetId,
      Map<String, List<InjectorSimple>> sourcesByFindingId,
      Map<String, Map<String, BigDecimal>> cvssScores) {
    return FindingSimple.builder()
        .id(finding.getId())
        .type(finding.getType())
        .value(finding.getValueDisplay())
        .asset(
            Optional.ofNullable(finding.getAsset())
                .map(endpointMapper::toEndpointSimple)
                .orElse(null))
        .sources(sourcesByFindingId.getOrDefault(finding.getId(), List.of()))
        .cvssScore(cvssScoreOf(finding, cvssScores))
        .firstSeen(firstSeenOf(finding))
        .lastSeen(lastSeenOf(finding))
        .observation(finding.getObservation())
        .origin(finding.getOrigin())
        .deprecated(toDeprecatedFields(finding, attributes, assetGroupsByAssetId))
        .build();
  }

  private FindingSimpleDeprecatedFields toDeprecatedFields(
      Finding finding,
      Set<FindingSimpleDeprecatedAttribute> attributes,
      Map<String, List<AssetGroup>> assetGroupsByAssetId) {
    // The simulation and the scenario are reached through the inject of the latest occurrence
    Optional<Inject> inject =
        Collections.disjoint(attributes, OCCURRENCE_CHAIN)
            ? Optional.empty()
            : latestOccurrence(finding).map(FindingOccurrence::getInject);
    Optional<Exercise> simulation =
        attributes.contains(FindingSimpleDeprecatedAttribute.SIMULATION)
                || attributes.contains(FindingSimpleDeprecatedAttribute.SCENARIO)
            ? inject.map(Inject::getExercise)
            : Optional.empty();
    return FindingSimpleDeprecatedFields.builder()
        .creationDate(
            attributes.contains(FindingSimpleDeprecatedAttribute.CREATED_AT)
                ? finding.getCreationDate()
                : null)
        .updateDate(
            attributes.contains(FindingSimpleDeprecatedAttribute.UPDATED_AT)
                ? finding.getUpdateDate()
                : null)
        .assets(
            attributes.contains(FindingSimpleDeprecatedAttribute.ASSETS)
                ? assetsOf(finding).stream()
                    .map(endpointMapper::toEndpointSimple)
                    .collect(Collectors.toSet())
                : null)
        .assetGroups(
            attributes.contains(FindingSimpleDeprecatedAttribute.ASSET_GROUPS)
                ? assetGroupsOf(finding, assetGroupsByAssetId)
                : null)
        .inject(
            attributes.contains(FindingSimpleDeprecatedAttribute.INJECT)
                ? inject.map(injectMapper::toInjectSimple).orElse(null)
                : null)
        .simulation(
            attributes.contains(FindingSimpleDeprecatedAttribute.SIMULATION)
                ? simulation.map(exerciseMapper::toExerciseSimple).orElse(null)
                : null)
        .scenario(
            attributes.contains(FindingSimpleDeprecatedAttribute.SCENARIO)
                ? scenarioOf(simulation)
                : null)
        .teams(
            attributes.contains(FindingSimpleDeprecatedAttribute.TEAMS)
                ? finding.getTeams().stream()
                    .map(
                        team ->
                            TargetSimple.builder()
                                .id(team.getId())
                                .name(team.getName())
                                .type(TargetType.TEAMS)
                                .build())
                    .collect(Collectors.toSet())
                : null)
        .users(
            attributes.contains(FindingSimpleDeprecatedAttribute.USERS)
                ? usersOf(finding).stream()
                    .map(
                        user ->
                            TargetSimple.builder()
                                .id(user.getId())
                                .name(user.getNameOrEmail())
                                .type(TargetType.PLAYERS)
                                .build())
                    .collect(Collectors.toSet())
                : null)
        .build();
  }

  /** The score of a CVE finding in its own tenant, null for any other finding. */
  private static BigDecimal cvssScoreOf(
      Finding finding, Map<String, Map<String, BigDecimal>> cvssScores) {
    if (finding.getType() != ContractOutputType.CVE) {
      return null;
    }
    return cvssScores
        .getOrDefault(finding.getTenant().getId(), Map.of())
        .get(finding.getValue().toUpperCase(Locale.ROOT));
  }

  private ScenarioSimple scenarioOf(Optional<Exercise> simulation) {
    return simulation.map(Exercise::getScenario).map(ScenarioSimple::fromScenario).orElse(null);
  }

  private TargetSimple toLocation(FindingLocation location) {
    if (location == null) {
      return null;
    }
    if (location.getAsset() != null) {
      EndpointSimple asset = endpointMapper.toEndpointSimple(location.getAsset());
      return TargetSimple.builder()
          .id(asset.getId())
          .name(asset.getName())
          .type(TargetType.ASSETS)
          .category(asset.getCategory())
          .subtype(asset.getPlatform())
          .build();
    }
    if (location.getUser() != null) {
      User user = location.getUser();
      return TargetSimple.builder()
          .id(user.getId())
          .name(user.getNameOrEmail())
          .type(TargetType.PLAYERS)
          .build();
    }
    return null;
  }

  /**
   * First detection of a finding row: its first seen, or its creation time when the detection time
   * is unknown (rows written before first/last seen existed). Same rule as the summary aggregate.
   */
  public static Instant firstSeenOf(Finding finding) {
    return Optional.ofNullable(finding.getFirstSeen()).orElse(finding.getCreationDate());
  }

  /**
   * Last detection of a finding row: its last seen, or its last write time when the detection time
   * is unknown. Never the write time when a detection time exists: any write moves it.
   */
  public static Instant lastSeenOf(Finding finding) {
    return Optional.ofNullable(finding.getLastSeen()).orElse(finding.getUpdateDate());
  }

  private static Optional<FindingOccurrence> latestOccurrence(Finding finding) {
    return finding.getOccurrences().stream()
        .filter(occurrence -> occurrence.getInject() != null)
        .max(Comparator.comparing(FindingOccurrence::getDate));
  }
}
