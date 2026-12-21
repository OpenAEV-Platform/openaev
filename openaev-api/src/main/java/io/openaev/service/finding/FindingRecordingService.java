package io.openaev.service.finding;

import static io.openaev.helper.StreamHelper.fromIterable;

import io.openaev.context.TxCtx;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingKey;
import io.openaev.database.model.FindingLocation;
import io.openaev.database.model.FindingLocationKeys;
import io.openaev.database.model.FindingObservation;
import io.openaev.database.model.FindingStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.FindingLocationRepository;
import io.openaev.database.repository.FindingOccurrenceRepository;
import io.openaev.database.repository.FindingRepository;
import io.openaev.finding.identity.DetectedFinding;
import io.openaev.finding.identity.LocationIdentity;
import io.openaev.finding.identity.LocationIdentity.AssetLocation;
import io.openaev.finding.identity.LocationIdentity.UnknownLocation;
import io.openaev.finding.identity.LocationIdentity.UserLocation;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.tag.TagService;
import io.openaev.service.AssetService;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.ReferenceResolver;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The single entry point to write findings: what an inject detected, and when. */
@Service
@RequiredArgsConstructor
public class FindingRecordingService {

  private final FindingRepository findingRepository;
  private final FindingLocationRepository findingLocationRepository;
  private final FindingOccurrenceService findingOccurrenceService;
  private final FindingOccurrenceRepository findingOccurrenceRepository;
  private final TagService tagService;
  private final AssetService assetService;
  private final TenantUserService tenantUserService;
  private final InjectService injectService;
  private final ReferenceResolver referenceResolver;
  private final EntityManager entityManager;

  /**
   * Records the findings an inject detected and their occurrence on it, in a transaction of its
   * own: a failure leaves neither a finding without occurrence nor the caller's work rolled back.
   * Detections sharing a finding key make one finding: the most recent gives its value and name,
   * the first the field of its occurrence, and their tags add up.
   *
   * @return the findings, found or created
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
  public List<Finding> recordFindingsByInject(
      @NotNull final TxCtx ctx,
      @NotNull final Inject inject,
      @NotNull final List<DetectedFinding> detections) {
    if (detections.isEmpty()) {
      return List.of();
    }
    String tenantId = singleTenantOf(ctx, inject.getId());
    Instant date = FindingOccurrenceService.occurrenceDate(inject);

    // 1 - keep only the assets and users that exist in the tenant
    // and the assets the launcher of the inject may see
    List<DetectedFinding> detectedFindings =
        withoutAssetsHiddenFromLauncher(inject, withKnownLocations(tenantId, detections));

    // 2 - find or create the locations (based on their key)
    List<FindingLocation> findingLocations =
        upsertLocations(detectedFindings.stream().map(DetectedFinding::location).toList());

    // 3 - find or create the findings, with their tags; a detection makes the finding open
    // again, set by this inject (a re-test that reproduces it lands here too), marked before the
    // save so the row is written once and publishes one event
    List<Finding> findings =
        upsertFindings(tenantId, inject.getId(), date, detectedFindings, findingLocations, null);

    // 4 - record their occurrence on the inject, with the field of their first detection and how
    // it was observed
    findingOccurrenceService.recordOccurrences(
        inject,
        date,
        findings,
        firstFieldByFindingId(detectedFindings, findings, findingLocations),
        observationByFindingId(date, detectedFindings, findings, findingLocations));
    return findings;
  }

  /**
   * Records the findings an external source pushed (XTM One distributing what a scanner reported),
   * with no inject: one finding per type, value and location, so several sources and a simulation
   * on one asset and CVE stay one finding. A new finding is open and carries {@code origin}; an
   * existing one keeps its status (a re-test that disproved it is not undone by a scanner's push)
   * unless it was resolved, and only a simulation makes it active. The occurrences are written by
   * the caller, which knows each detection's external key.
   *
   * @return per detection, in the order given, the finding it was recorded on
   */
  @Transactional(rollbackFor = Exception.class)
  public List<Finding> recordExternalFindings(
      @NotNull final String tenantId,
      final String origin,
      @NotNull final Instant date,
      @NotNull final List<DetectedFinding> detections) {
    if (detections.isEmpty()) {
      return List.of();
    }
    List<DetectedFinding> detectedFindings = withKnownLocations(tenantId, detections);
    List<FindingLocation> findingLocations =
        upsertLocations(detectedFindings.stream().map(DetectedFinding::location).toList());
    List<Finding> findings =
        upsertFindings(
            tenantId,
            null,
            date,
            detectedFindings,
            findingLocations,
            origin == null ? EXTERNAL_WITHOUT_ORIGIN : origin);
    Map<String, FindingLocation> findingLocationByKey = findingLocationByKey(findingLocations);
    Map<FindingKey, Finding> findingByKey =
        findings.stream().collect(Collectors.toMap(FindingKey::of, finding -> finding));
    return detectedFindings.stream()
        .map(detection -> findingByKey.get(findingKeyOf(detection, findingLocationByKey)))
        .toList();
  }

  // An external push names no platform: the finding is still marked as external-born, empty
  private static final String EXTERNAL_WITHOUT_ORIGIN = "";

  /**
   * Resolves, among {@code findings}, those left with no standing occurrence (an inject's, or an
   * external one not withdrawn), counted in one grouped query. Runs in the caller's transaction.
   */
  @Transactional(rollbackFor = Exception.class)
  public void resolveFindingsWithoutStandingOccurrence(
      @NotNull final Collection<Finding> findings, @NotNull final Instant date) {
    if (findings.isEmpty()) {
      return;
    }
    Set<String> standing =
        findingOccurrenceRepository.findFindingIdsWithStandingOccurrence(
            findings.stream().map(Finding::getId).toList());
    List<Finding> resolved =
        findings.stream().filter(finding -> !standing.contains(finding.getId())).toList();
    resolved.forEach(
        finding -> {
          finding.setStatus(FindingStatus.RESOLVED);
          finding.setUpdateDate(date);
        });
    findingRepository.saveAll(resolved);
  }

  /**
   * An asset or a user that does not exist, or that belongs to another tenant, becomes the unknown
   * location: the finding is kept, without a target. The assets are read in the transaction's scope
   * and the users among the tenant's members, so another tenant's are not found.
   */
  private List<DetectedFinding> withKnownLocations(
      String tenantId, List<DetectedFinding> detections) {
    Set<String> knownAssetIds =
        assetService
            .assets(
                detections.stream()
                    .map(detection -> assetIdOf(detection.location()))
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList())
            .stream()
            .map(Asset::getId)
            .collect(Collectors.toSet());
    Set<String> knownUserIds =
        tenantUserService
            .findMembers(
                tenantId,
                detections.stream()
                    .map(detection -> userIdOf(detection.location()))
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList())
            .stream()
            .map(User::getId)
            .collect(Collectors.toSet());
    return detections.stream()
        .map(
            detection ->
                switch (detection.location()) {
                  case AssetLocation(String assetId) when !knownAssetIds.contains(assetId) ->
                      withUnknownLocation(detection);
                  case UserLocation(String userId) when !knownUserIds.contains(userId) ->
                      withUnknownLocation(detection);
                  default -> detection;
                })
        .toList();
  }

  /**
   * An asset the launcher of the inject may not see becomes the unknown location, as an asset that
   * does not exist: the finding is recorded without a target.
   */
  private List<DetectedFinding> withoutAssetsHiddenFromLauncher(
      Inject inject, List<DetectedFinding> detections) {
    Set<String> hiddenAssetIds =
        injectService.findAssetIdsHiddenFromLauncher(
            inject,
            detections.stream()
                .map(detection -> assetIdOf(detection.location()))
                .filter(Objects::nonNull)
                .distinct()
                .toList());
    return detections.stream()
        .map(
            detection ->
                detection.location() instanceof AssetLocation(String assetId)
                        && hiddenAssetIds.contains(assetId)
                    ? withUnknownLocation(detection)
                    : detection)
        .toList();
  }

  private static DetectedFinding withUnknownLocation(DetectedFinding detection) {
    return detection.toBuilder().location(UnknownLocation.INSTANCE).build();
  }

  /**
   * The tenant the findings are written in: the transaction's scope and the row's tenant are one
   * value, and {@code findings.tenant_id} is NOT NULL.
   *
   * @throws IllegalStateException when the scope names anything but exactly one tenant
   */
  private static String singleTenantOf(TxCtx ctx, String injectId) {
    return switch (ctx) {
      case TxCtx.Restricted restricted when restricted.tenantIds().size() == 1 ->
          restricted.tenantIds().get(0);
      default ->
          throw new IllegalStateException(
              "Cannot write a finding for inject "
                  + injectId
                  + " without a single-tenant scope: findings.tenant_id is NOT NULL and the row"
                  + " would be unattributed. The caller must resolve the tenant from the"
                  + " inject.");
    };
  }

  // -- LOCATIONS --

  private List<FindingLocation> upsertLocations(List<LocationIdentity> locations) {
    Map<String, LocationIdentity> locationByKey =
        locations.stream()
            .collect(
                Collectors.toMap(
                    FindingRecordingService::findingLocationKeyOf,
                    location -> location,
                    (a, b) -> a));
    List<FindingLocation> existing =
        findingLocationRepository.findByLocationKeyIn(locationByKey.keySet());
    Set<String> existingKeys =
        existing.stream().map(FindingLocation::getLocationKey).collect(Collectors.toSet());

    List<FindingLocation> missing =
        locationByKey.entrySet().stream()
            .filter(entry -> !existingKeys.contains(entry.getKey()))
            .map(entry -> newFindingLocation(entry.getValue()))
            .toList();
    List<FindingLocation> added = findingLocationRepository.saveAll(missing);
    return Stream.concat(existing.stream(), added.stream()).toList();
  }

  private FindingLocation newFindingLocation(LocationIdentity location) {
    FindingLocation findingLocation = new FindingLocation();
    findingLocation.setAsset(referenceResolver.resolve(assetIdOf(location), Asset.class));
    findingLocation.setUser(referenceResolver.resolve(userIdOf(location), User.class));
    findingLocation.setLocationKey(findingLocationKeyOf(location));
    return findingLocation;
  }

  // -- FINDINGS --

  private List<Finding> upsertFindings(
      String tenantId,
      String injectId,
      Instant occurrenceDate,
      List<DetectedFinding> detectedFindings,
      List<FindingLocation> findingLocations,
      String externalOrigin) {
    Map<String, FindingLocation> findingLocationByKey = findingLocationByKey(findingLocations);
    Map<FindingKey, List<DetectedFinding>> detectionsByKey =
        detectedFindings.stream()
            .collect(
                Collectors.groupingBy(
                    detection -> findingKeyOf(detection, findingLocationByKey),
                    LinkedHashMap::new,
                    Collectors.toList()));
    Map<String, Tag> tagById =
        tagService
            .tagsInTenant(
                detectedFindings.stream()
                    .flatMap(detection -> detection.tagIds().stream())
                    .distinct()
                    .toList(),
                tenantId)
            .stream()
            .collect(Collectors.toMap(Tag::getId, tag -> tag));

    List<Finding> existing = findFindingsByKeysForUpdate(tenantId, detectionsByKey.keySet());
    Set<FindingKey> existingKeys =
        existing.stream().map(FindingKey::of).collect(Collectors.toSet());
    List<List<DetectedFinding>> missing =
        detectionsByKey.entrySet().stream()
            .filter(entry -> !existingKeys.contains(entry.getKey()))
            .map(Map.Entry::getValue)
            .toList();

    List<Finding> updated =
        refreshExistingFindings(
            existing, detectionsByKey, tagById, injectId, occurrenceDate, externalOrigin != null);
    List<Finding> added =
        addFindings(
            tenantId,
            injectId,
            occurrenceDate,
            missing,
            findingLocationByKey,
            tagById,
            externalOrigin);
    return Stream.concat(updated.stream(), added.stream()).toList();
  }

  private List<Finding> refreshExistingFindings(
      List<Finding> existing,
      Map<FindingKey, List<DetectedFinding>> detectionsByKey,
      Map<String, Tag> tagById,
      String injectId,
      Instant occurrenceDate,
      boolean external) {
    for (Finding finding : existing) {
      List<DetectedFinding> detections = detectionsByKey.get(FindingKey.of(finding));
      refreshFinding(finding, detections.getLast(), seenDate(occurrenceDate, detections));
      if (observationOf(detections) == FindingObservation.ACTIVE) {
        finding.setObservation(FindingObservation.ACTIVE);
      }
      addTags(finding, detections, tagById);
      if (!external) {
        FindingRetestService.markDetected(finding, injectId);
      } else if (finding.getStatus() == FindingStatus.RESOLVED) {
        // A source reporting it again after every occurrence was withdrawn reopens it
        finding.setStatus(FindingStatus.OPEN);
      }
      finding.setUpdateDate(Instant.now());
    }
    return fromIterable(findingRepository.saveAll(existing));
  }

  private List<Finding> addFindings(
      String tenantId,
      String injectId,
      Instant occurrenceDate,
      List<List<DetectedFinding>> missing,
      Map<String, FindingLocation> findingLocationByKey,
      Map<String, Tag> tagById,
      String externalOrigin) {
    List<Finding> newFindings = new ArrayList<>();
    for (List<DetectedFinding> detections : missing) {
      DetectedFinding last = detections.getLast();
      Finding finding = new Finding();
      finding.setTenant(new Tenant(tenantId));
      finding.setType(last.type());
      finding.setValue(last.value());
      finding.setName(last.name());
      finding.setValueHash(last.valueHash());
      finding.setLocation(findingLocationByKey.get(findingLocationKeyOf(last.location())));
      Instant seen = seenDate(occurrenceDate, detections);
      finding.setFirstSeen(seen);
      finding.setLastSeen(seen);
      finding.setObservation(observationOf(detections));
      if (externalOrigin != null && !externalOrigin.isEmpty()) {
        finding.setOrigin(externalOrigin);
      }
      addTags(finding, detections, tagById);
      FindingRetestService.markDetected(finding, injectId);
      newFindings.add(finding);
    }
    return fromIterable(findingRepository.saveAll(newFindings));
  }

  // Locked in id order: concurrent batches refresh a finding one after the other, without deadlock
  private List<Finding> findFindingsByKeysForUpdate(String tenantId, Set<FindingKey> keys) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    CriteriaQuery<Finding> query = cb.createQuery(Finding.class);
    Root<Finding> finding = query.from(Finding.class);
    Predicate[] identities =
        keys.stream()
            .map(
                key ->
                    cb.and(
                        cb.equal(finding.get("type"), key.type()),
                        cb.equal(finding.get("valueHash"), key.valueHash()),
                        cb.equal(finding.get("location").get("id"), key.locationId())))
            .toArray(Predicate[]::new);
    query
        .where(cb.equal(finding.get("tenant").get("id"), tenantId), cb.or(identities))
        .orderBy(cb.asc(finding.get("id")));
    return entityManager
        .createQuery(query)
        .setLockMode(LockModeType.PESSIMISTIC_WRITE)
        .getResultList();
  }

  // -- OBSERVATION --

  /**
   * When a detection was observed: the source's own time for a passive lookup, never later than the
   * inject's date (a source clock ahead of ours, or a bogus timestamp, cannot move a finding into
   * the future); the inject's date otherwise.
   */
  static Instant seenDate(Instant occurrenceDate, DetectedFinding detection) {
    Instant observedAt = detection.observedAt();
    return observedAt == null || observedAt.isAfter(occurrenceDate) ? occurrenceDate : observedAt;
  }

  // The detections of one finding in one batch: the most recent observation among them
  private static Instant seenDate(Instant occurrenceDate, List<DetectedFinding> detections) {
    return detections.stream()
        .map(detection -> seenDate(occurrenceDate, detection))
        .max(Instant::compareTo)
        .orElse(occurrenceDate);
  }

  // Active as soon as one detection is
  private static FindingObservation observationOf(List<DetectedFinding> detections) {
    return detections.stream().anyMatch(d -> d.observation() == FindingObservation.ACTIVE)
        ? FindingObservation.ACTIVE
        : FindingObservation.PASSIVE;
  }

  // The latest detection gives the value and the name; the seen dates only widen
  private static void refreshFinding(
      Finding finding, DetectedFinding detection, Instant occurrenceDate) {
    // An older inject recorded late keeps the value and the name of the more recent one
    if (finding.getLastSeen() == null || !occurrenceDate.isBefore(finding.getLastSeen())) {
      finding.setValue(detection.value());
      finding.setName(detection.name());
    }
    if (finding.getFirstSeen() == null || occurrenceDate.isBefore(finding.getFirstSeen())) {
      finding.setFirstSeen(occurrenceDate);
    }
    if (finding.getLastSeen() == null || occurrenceDate.isAfter(finding.getLastSeen())) {
      finding.setLastSeen(occurrenceDate);
    }
  }

  // The tags of every detection, so the tags of one finding add up; an unknown tag is skipped
  private static boolean addTags(
      Finding finding, List<DetectedFinding> detections, Map<String, Tag> tagById) {
    return finding
        .getTags()
        .addAll(
            detections.stream()
                .flatMap(detection -> detection.tagIds().stream())
                .map(tagById::get)
                .filter(Objects::nonNull)
                .toList());
  }

  // -- OCCURRENCES --

  // The occurrence keeps the field of the first detection of its finding
  private static Map<String, String> firstFieldByFindingId(
      List<DetectedFinding> detectedFindings,
      List<Finding> findings,
      List<FindingLocation> findingLocations) {
    Map<String, FindingLocation> findingLocationByKey = findingLocationByKey(findingLocations);
    Map<FindingKey, String> findingIdByKey =
        findings.stream().collect(Collectors.toMap(FindingKey::of, Finding::getId));
    Map<String, String> firstFieldByFindingId = new HashMap<>();
    for (DetectedFinding detection : detectedFindings) {
      firstFieldByFindingId.putIfAbsent(
          findingIdByKey.get(findingKeyOf(detection, findingLocationByKey)), detection.field());
    }
    return firstFieldByFindingId;
  }

  // How each finding was observed in this batch, for its occurrence
  private static Map<String, FindingOccurrenceService.Observed> observationByFindingId(
      Instant occurrenceDate,
      List<DetectedFinding> detectedFindings,
      List<Finding> findings,
      List<FindingLocation> findingLocations) {
    Map<String, FindingLocation> findingLocationByKey = findingLocationByKey(findingLocations);
    Map<FindingKey, String> findingIdByKey =
        findings.stream().collect(Collectors.toMap(FindingKey::of, Finding::getId));
    Map<String, List<DetectedFinding>> detectionsByFindingId = new HashMap<>();
    for (DetectedFinding detection : detectedFindings) {
      detectionsByFindingId
          .computeIfAbsent(
              findingIdByKey.get(findingKeyOf(detection, findingLocationByKey)),
              id -> new ArrayList<>())
          .add(detection);
    }
    Map<String, FindingOccurrenceService.Observed> observedByFindingId = new HashMap<>();
    detectionsByFindingId.forEach(
        (findingId, detections) -> {
          FindingObservation observation = observationOf(detections);
          observedByFindingId.put(
              findingId,
              new FindingOccurrenceService.Observed(
                  observation == FindingObservation.PASSIVE
                      ? seenDate(occurrenceDate, detections)
                      : null,
                  observation));
        });
    return observedByFindingId;
  }

  // -- KEYS --

  private static String assetIdOf(LocationIdentity location) {
    return location instanceof AssetLocation(String assetId) ? assetId : null;
  }

  private static String userIdOf(LocationIdentity location) {
    return location instanceof UserLocation(String userId) ? userId : null;
  }

  private static String findingLocationKeyOf(LocationIdentity location) {
    return FindingLocationKeys.keyOf(assetIdOf(location), userIdOf(location));
  }

  private static Map<String, FindingLocation> findingLocationByKey(
      List<FindingLocation> findingLocations) {
    return findingLocations.stream()
        .collect(Collectors.toMap(FindingLocation::getLocationKey, location -> location));
  }

  private static FindingKey findingKeyOf(
      DetectedFinding detection, Map<String, FindingLocation> findingLocationByKey) {
    return new FindingKey(
        detection.type(),
        detection.valueHash(),
        findingLocationByKey.get(findingLocationKeyOf(detection.location())).getId());
  }
}
