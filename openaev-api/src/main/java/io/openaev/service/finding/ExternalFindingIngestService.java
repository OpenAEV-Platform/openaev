package io.openaev.service.finding;

import io.openaev.database.model.Asset;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingObservation;
import io.openaev.database.model.FindingOccurrence;
import io.openaev.database.model.FindingStatus;
import io.openaev.database.model.User;
import io.openaev.database.repository.FindingOccurrenceRepository;
import io.openaev.database.repository.FindingRepository;
import io.openaev.finding.identity.DetectedFinding;
import io.openaev.finding.identity.LocationIdentity.AssetLocation;
import io.openaev.rest.asset.endpoint.form.EndpointInput;
import io.openaev.rest.finding.form.ExternalFindingCloseInput;
import io.openaev.rest.finding.form.ExternalFindingIngestInput;
import io.openaev.rest.finding.form.ExternalFindingInput;
import io.openaev.rest.finding.form.ExternalFindingResult;
import io.openaev.service.AssetService;
import io.openaev.service.EndpointService;
import io.openaev.service.UserService;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Findings an external source reports with no inject (#10469): XTM One distributes the scanner and
 * code-scanning findings it reads. Each is a PASSIVE occurrence named by its source and the
 * source's own key, on one finding per asset and CVE, so several sources and a simulation on one
 * asset and CVE stay one finding. The ingest is idempotent on the source and its key; the source
 * withdraws its occurrence, and the finding is resolved once no occurrence stands.
 */
@Service
@RequiredArgsConstructor
public class ExternalFindingIngestService {

  public static final String CREATED = "created";
  public static final String UNCHANGED = "unchanged";
  public static final String REOPENED = "reopened";
  public static final String CLOSED = "closed";
  public static final String NOT_FOUND = "not_found";
  public static final String REJECTED = "rejected";

  /** The field an external occurrence is recorded under: no contract output produced it. */
  public static final String EXTERNAL_FIELD = "external";

  private final FindingRecordingService findingRecordingService;
  private final FindingOccurrenceRepository findingOccurrenceRepository;
  private final FindingRepository findingRepository;
  private final EndpointService endpointService;
  private final AssetService assetService;
  private final UserService userService;

  // -- INGEST --

  /**
   * Records the batch: per finding, the asset matched or created from the scanner's identity keys,
   * the finding found or created, and the PASSIVE occurrence of the source added once.
   *
   * @return one result per external id of the batch, in its order (the last of a repeated id wins)
   */
  @Transactional(rollbackFor = Exception.class)
  public List<ExternalFindingResult> ingest(
      @NotNull final String tenantId, @NotNull final ExternalFindingIngestInput input) {
    Instant now = Instant.now();
    String source = input.source().trim();
    String origin = StringUtils.trimToNull(input.origin());
    String authorId =
        Optional.ofNullable(userService.currentUserOrNull()).map(User::getId).orElse(null);

    // The last report of an external id wins, as a source re-sends its current view
    Map<String, ExternalFindingInput> byExternalId = new LinkedHashMap<>();
    for (ExternalFindingInput finding : input.findings()) {
      byExternalId.remove(finding.externalId());
      byExternalId.put(finding.externalId(), finding);
    }

    List<ExternalFindingResult> results = new ArrayList<>();
    List<ExternalFindingInput> accepted = new ArrayList<>();
    List<DetectedFinding> detections = new ArrayList<>();
    Map<String, String> assetIdByExternalId = new HashMap<>();
    for (ExternalFindingInput finding : byExternalId.values()) {
      Optional<String> assetId = resolveAsset(tenantId, finding);
      if (assetId.isEmpty()) {
        results.add(
            new ExternalFindingResult(finding.externalId(), null, null, null, REJECTED, null));
        continue;
      }
      assetIdByExternalId.put(finding.externalId(), assetId.get());
      accepted.add(finding);
      detections.add(detectionOf(finding, assetId.get(), now));
    }

    List<Finding> findings =
        findingRecordingService.recordExternalFindings(tenantId, origin, now, detections);
    // The source's occurrences already recorded, keyed by finding and external id: a key that
    // moved to another asset makes a new occurrence on the finding of that asset
    Map<String, FindingOccurrence> existingByKey = new HashMap<>();
    if (!accepted.isEmpty()) {
      findingOccurrenceRepository
          .findExternal(
              tenantId, source, accepted.stream().map(ExternalFindingInput::externalId).toList())
          .forEach(
              occurrence ->
                  existingByKey.put(
                      occurrenceKey(occurrence.getFinding().getId(), occurrence.getExternalId()),
                      occurrence));
    }

    List<FindingOccurrence> toSave = new ArrayList<>();
    List<FindingOccurrence> occurrences = new ArrayList<>();
    List<String> outcomes = new ArrayList<>();
    for (int i = 0; i < accepted.size(); i++) {
      ExternalFindingInput reported = accepted.get(i);
      Finding finding = findings.get(i);
      String key = occurrenceKey(finding.getId(), reported.externalId());
      FindingOccurrence occurrence = existingByKey.get(key);
      occurrences.add(occurrence);
      if (occurrence != null) {
        if (occurrence.getClosedAt() != null) {
          occurrence.setClosedAt(null);
          toSave.add(occurrence);
          outcomes.add(REOPENED);
        } else {
          outcomes.add(UNCHANGED);
        }
        continue;
      }
      occurrence = newExternalOccurrence(finding, now, reported, source, origin, authorId);
      toSave.add(occurrence);
      existingByKey.put(key, occurrence);
      occurrences.set(i, occurrence);
      outcomes.add(CREATED);
    }
    findingOccurrenceRepository.saveAll(toSave);
    reopenResolved(findings, now);

    for (int i = 0; i < accepted.size(); i++) {
      ExternalFindingInput finding = accepted.get(i);
      results.add(
          new ExternalFindingResult(
              finding.externalId(),
              findings.get(i).getId(),
              occurrences.get(i).getId(),
              assetIdByExternalId.get(finding.externalId()),
              outcomes.get(i),
              findings.get(i).getStatus()));
    }
    return results;
  }

  // -- WITHDRAW --

  /**
   * Withdraws the occurrences of the source: each is closed, and a finding left with no standing
   * occurrence (an inject's, or another source's not withdrawn) is resolved.
   */
  @Transactional(rollbackFor = Exception.class)
  public List<ExternalFindingResult> close(
      @NotNull final String tenantId, @NotNull final ExternalFindingCloseInput input) {
    Instant now = Instant.now();
    Set<String> externalIds = new LinkedHashSet<>(input.externalIds());
    // A key the source moved between assets has an occurrence on each finding: all are withdrawn
    List<FindingOccurrence> found =
        findingOccurrenceRepository.findExternal(tenantId, input.source().trim(), externalIds);
    Map<String, FindingOccurrence> byExternalId =
        found.stream()
            .collect(Collectors.toMap(FindingOccurrence::getExternalId, o -> o, (a, b) -> b));
    List<FindingOccurrence> closed = new ArrayList<>();
    for (FindingOccurrence occurrence : found) {
      if (occurrence.getClosedAt() == null) {
        occurrence.setClosedAt(now);
        closed.add(occurrence);
      }
    }
    findingOccurrenceRepository.saveAllAndFlush(closed);

    Map<String, Finding> touched = new LinkedHashMap<>();
    closed.forEach(
        occurrence ->
            touched.putIfAbsent(occurrence.getFinding().getId(), occurrence.getFinding()));
    List<Finding> resolved = new ArrayList<>();
    for (Finding finding : touched.values()) {
      if (!findingOccurrenceRepository.hasStandingOccurrence(finding.getId())) {
        finding.setStatus(FindingStatus.RESOLVED);
        finding.setUpdateDate(now);
        resolved.add(finding);
      }
    }
    findingRepository.saveAll(resolved);

    List<ExternalFindingResult> results = new ArrayList<>();
    for (String externalId : externalIds) {
      FindingOccurrence occurrence = byExternalId.get(externalId);
      results.add(
          occurrence == null
              ? new ExternalFindingResult(externalId, null, null, null, NOT_FOUND, null)
              : new ExternalFindingResult(
                  externalId,
                  occurrence.getFinding().getId(),
                  occurrence.getId(),
                  null,
                  CLOSED,
                  occurrence.getFinding().getStatus()));
    }
    return results;
  }

  // -- ASSET --

  /**
   * The asset of the finding: the one named when it is in the tenant, else the endpoint matched by
   * the scanner's identity keys (external reference, hostname and an IP, hostname and a MAC), else
   * one created from them. A finding that names no key at all is rejected.
   */
  Optional<String> resolveAsset(String tenantId, ExternalFindingInput finding) {
    if (StringUtils.isNotBlank(finding.assetId())) {
      List<Asset> named = assetService.assets(List.of(finding.assetId()), tenantId);
      if (!named.isEmpty()) {
        return Optional.of(named.getFirst().getId());
      }
    }
    EndpointInput endpoint = endpointInputOf(finding);
    if (endpoint == null) {
      return Optional.empty();
    }
    Optional<Endpoint> existing =
        endpointService.findExistingEndpointForCreation(endpoint, tenantId);
    return Optional.of(
        existing.orElseGet(() -> endpointService.createEndpoint(endpoint, tenantId)).getId());
  }

  /**
   * The endpoint the scanner describes. Its external reference is the cloud or scanner id, else the
   * lower-case hostname: a host a scanner reports with no address is matched again on the next push
   * instead of created twice.
   */
  static EndpointInput endpointInputOf(ExternalFindingInput finding) {
    String hostname = StringUtils.trimToNull(finding.hostname());
    List<String> ips = Optional.ofNullable(finding.ips()).orElse(List.of());
    List<String> macs = Optional.ofNullable(finding.macAddresses()).orElse(List.of());
    String cloudId = StringUtils.trimToNull(finding.cloudId());
    if (hostname == null && ips.isEmpty() && macs.isEmpty() && cloudId == null) {
      return null;
    }
    EndpointInput input = new EndpointInput();
    input.setHostname(hostname);
    input.setIps(ips.isEmpty() ? null : ips.toArray(String[]::new));
    input.setMacAddresses(macs.isEmpty() ? null : macs.toArray(String[]::new));
    input.setExternalReference(
        cloudId != null ? cloudId : hostname != null ? hostname.toLowerCase(Locale.ROOT) : null);
    input.setPlatform(Endpoint.PLATFORM_TYPE.Unknown);
    input.setArch(Endpoint.PLATFORM_ARCH.Unknown);
    input.setName(
        StringUtils.firstNonBlank(
            finding.assetName(),
            hostname,
            ips.isEmpty() ? null : ips.getFirst(),
            cloudId,
            macs.isEmpty() ? null : macs.getFirst()));
    return input;
  }

  // -- PRIVATE --

  private static String occurrenceKey(String findingId, String externalId) {
    return findingId + "\u0000" + externalId;
  }

  // A finding a source reports again after it was resolved stands again
  private void reopenResolved(List<Finding> findings, Instant now) {
    List<Finding> reopened = new ArrayList<>();
    for (Finding finding : new LinkedHashSet<>(findings)) {
      if (finding.getStatus() == FindingStatus.RESOLVED) {
        finding.setStatus(FindingStatus.OPEN);
        finding.setUpdateDate(now);
        reopened.add(finding);
      }
    }
    findingRepository.saveAll(reopened);
  }

  private static DetectedFinding detectionOf(
      ExternalFindingInput finding, String assetId, Instant now) {
    String cve = finding.cve().trim().toUpperCase(Locale.ROOT);
    return DetectedFinding.builder()
        .type(ContractOutputType.CVE)
        .value(cve)
        .field(EXTERNAL_FIELD)
        .name(StringUtils.defaultIfBlank(finding.name(), cve))
        .location(new AssetLocation(assetId))
        .observedAt(
            finding.observedAt() == null || finding.observedAt().isAfter(now)
                ? now
                : finding.observedAt())
        .observation(FindingObservation.PASSIVE)
        .build();
  }

  private static FindingOccurrence newExternalOccurrence(
      Finding finding,
      Instant now,
      ExternalFindingInput input,
      String source,
      String origin,
      String authorId) {
    FindingOccurrence occurrence = new FindingOccurrence();
    occurrence.setFinding(finding);
    occurrence.setDate(now);
    occurrence.setField(EXTERNAL_FIELD);
    occurrence.setObservedAt(
        input.observedAt() == null || input.observedAt().isAfter(now) ? now : input.observedAt());
    occurrence.setObservation(FindingObservation.PASSIVE);
    occurrence.setSource(source);
    occurrence.setExternalId(input.externalId());
    occurrence.setOrigin(origin);
    occurrence.setAuthorId(authorId);
    // Kept in sync so readers in the same session see it without a reload
    finding.getOccurrences().add(occurrence);
    return occurrence;
  }
}
