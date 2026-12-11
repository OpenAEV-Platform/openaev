package io.openaev.rest.finding;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;
import static io.openaev.utils.pagination.SearchPaginationInputMapper.translateFields;
import static io.openaev.utils.pagination.SearchPaginationInputMapper.withoutFilter;
import static org.springframework.util.StringUtils.hasText;

import com.fasterxml.jackson.databind.JsonNode;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.FindingOccurrenceRepository;
import io.openaev.database.repository.FindingRepository;
import io.openaev.database.repository.FindingRepository.FindingCountRow;
import io.openaev.database.specification.FindingSpecification;
import io.openaev.finding.identity.DetectedFinding;
import io.openaev.finding.identity.LocationIdentity;
import io.openaev.finding.identity.LocationIdentity.AssetLocation;
import io.openaev.rest.finding.form.ExternalFindingCloseInput;
import io.openaev.rest.finding.form.ExternalFindingIngestInput;
import io.openaev.rest.finding.form.ExternalFindingResult;
import io.openaev.rest.inject.service.ContractOutputContext;
import io.openaev.rest.inject.service.ExecutionProcessingContext;
import io.openaev.service.finding.ExternalFindingIngestService;
import io.openaev.service.finding.FindingRecordingService;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.SensitiveValueMaskingUtils;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class FindingService {

  private static final String HOST = "host";

  /** Optional on every object output: when the source itself observed the finding (ISO 8601). */
  public static final String OBSERVED_AT = "observed_at";

  /** Optional on every object output: {@code active} (default) or {@code passive}. */
  public static final String OBSERVATION = "observation";

  private static final String TYPE_FILTER = "finding_type";

  // Keeps a value under the 2704-byte row limit of the findings index on (type, displayed value)
  static final int MAX_VALUE_BYTES = 2048;

  private final EntityManager entityManager;

  /** Former filter keys, still accepted by the search and the notification triggers. */
  public static final Map<String, String> RENAMED_FILTER_KEYS =
      Map.of("finding_assets", "finding_asset", "finding_users", "finding_user");

  private final FindingRepository findingRepository;
  private final FindingOccurrenceRepository findingOccurrenceRepository;
  private final FindingRecordingService findingRecordingService;
  private final ExternalFindingIngestService externalFindingIngestService;
  private final FindingAssetGroupFilterResolver assetGroupFilterResolver;
  private final FindingTeamFilterResolver teamFilterResolver;

  // -- CRUD --

  /**
   * No production caller: only tests reach this. Kept because two tenant-isolation suites use it as
   * their subject, but it is a trap for the next person - an unscoped {@code findAll} on an
   * activated table returns nothing in production. Tracked for removal with its test callers.
   */
  public List<Finding> findings() {
    return fromIterable(this.findingRepository.findAll());
  }

  /** Loads a finding inside the request's tenant scope. Throws if not found there. */
  public Finding finding(@NotNull final TxCtx ctx, @NotNull final String id) {
    return this.findingRepository
        .findByIdAndTenantIdIn(id, TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx))
        .orElseThrow(() -> new EntityNotFoundException("Finding not found with id: " + id));
  }

  /**
   * Deletes the findings of the request's tenant scope among {@code ids}, with their occurrences,
   * and returns the ids deleted. An id outside the scope, or unknown, is skipped. The injects,
   * simulations, scenarios and assets the findings were linked to are never deleted: an occurrence
   * only references its inject, and the location of a finding is shared by the other findings of
   * that asset or user. Each deleted finding leaves the search index through the delete event of
   * the entity listener, in the same transaction.
   */
  public List<String> deleteFindings(
      @NotNull final TxCtx ctx, @NotNull final Collection<String> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    Collection<String> tenantIds = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    List<Finding> findings =
        this.findingRepository.findAllByIdInAndTenantIdIn(new HashSet<>(ids), tenantIds);
    if (findings.isEmpty()) {
      return List.of();
    }
    List<String> deletedIds = findings.stream().map(Finding::getId).toList();
    this.findingOccurrenceRepository.deleteByFindingIdIn(deletedIds);
    // The occurrence delete cleared the persistence context: load the findings again to remove them
    // through the entity listener, which takes them out of the search index.
    this.findingRepository.deleteAll(
        this.findingRepository.findAllByIdInAndTenantIdIn(deletedIds, tenantIds));
    return deletedIds;
  }

  /** Deletes one finding of the request's tenant scope. Throws if not found there. */
  public void deleteFinding(@NotNull final TxCtx ctx, @NotNull final String id) {
    if (deleteFindings(ctx, List.of(id)).isEmpty()) {
      throw new EntityNotFoundException("Finding not found with id: " + id);
    }
  }

  /**
   * The scope is applied inside the matching subquery too, so the filters and the text search only
   * read the findings of the scope; the text search is {@link FindingSpecification#textSearch}, one
   * EXISTS over the occurrences instead of a join per occurrence path (#10292, #10293).
   */
  @Transactional(readOnly = true)
  public Page<Finding> searchFindings(
      @NotNull final Specification<Finding> scope,
      @NotNull final SearchPaginationInput searchPaginationInput) {
    SearchPaginationInput input =
        this.teamFilterResolver.resolve(
            this.assetGroupFilterResolver.resolve(
                translateFields(searchPaginationInput, RENAMED_FILTER_KEYS)));
    return buildPaginationJPA(
        (specification, pageable) ->
            this.findingRepository.findAll(
                FindingSpecification.matching(scope, specification), pageable),
        input,
        Finding.class,
        FindingSpecification.textSearch(input.getTextSearch()));
  }

  /**
   * Records what an inject detected, retried once: two batches creating the same location, finding
   * or tag at once collide on its unique key, and the retry finds what the other one created.
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public List<Finding> recordFindingsByInject(
      @NotNull final TxCtx ctx,
      @NotNull final Inject inject,
      @NotNull final List<DetectedFinding> detections) {
    return recordWithRetry(ctx, inject, detections);
  }

  /**
   * Records the findings an external source reports, retried once like an inject's: two batches
   * creating the same finding or asset at once collide on its unique key, and the retry finds what
   * the other one created.
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public List<ExternalFindingResult> recordExternalFindings(
      @NotNull final TxCtx ctx,
      @NotNull final String tenantId,
      @NotNull final ExternalFindingIngestInput input) {
    try {
      return externalFindingIngestService.ingest(ctx, tenantId, input);
    } catch (DataIntegrityViolationException concurrentBatch) {
      return externalFindingIngestService.ingest(ctx, tenantId, input);
    }
  }

  /**
   * Withdraws the occurrences an external source reported; a finding left with no standing
   * occurrence is resolved.
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public List<ExternalFindingResult> closeExternalFindings(
      @NotNull final TxCtx ctx,
      @NotNull final String tenantId,
      @NotNull final ExternalFindingCloseInput input) {
    return externalFindingIngestService.close(ctx, tenantId, input);
  }

  /**
   * Records the findings of a structured output: an agent execution locates them on the asset whose
   * host they name (its own asset when none is named), an injector on the assets of the output.
   * Entries that fail {@code validator} are skipped: one malformed finding must not throw out of
   * the execution callback, which would leave the inject stuck.
   *
   * @param executionContext The context of the execution, containing information about whether it's
   *     an agent execution and relevant data for processing.
   * @param contractOutputContext The context of the contract output, providing details about the
   *     expected findings format and metadata.
   * @param structuredOutputNode The JSON node containing the raw data from which findings will be
   *     generated.
   * @param validator A predicate function to validate the format of each finding in the JSON node.
   * @param valueExtractor A function to extract the value for each finding from the JSON node.
   * @param locationExtractor A function to extract the locations (assets or users) of each finding
   *     from the JSON node (used for injector findings).
   */
  public void generateFindings(
      ExecutionProcessingContext executionContext,
      ContractOutputContext contractOutputContext,
      JsonNode structuredOutputNode,
      Predicate<JsonNode> validator,
      Function<JsonNode, String> valueExtractor,
      Function<JsonNode, List<LocationIdentity>> locationExtractor) {
    if (structuredOutputNode == null) {
      log.debug("Skipping findings: structuredOutputNode is null");
      return;
    }
    List<DetectedFinding> detections =
        executionContext.isAgentExecution()
            ? toAgentDetections(
                structuredOutputNode,
                executionContext.agent(),
                executionContext.valueTargetedAssetsMap(),
                contractOutputContext,
                validator,
                valueExtractor)
            : toInjectorDetections(
                structuredOutputNode,
                contractOutputContext,
                validator,
                valueExtractor,
                locationExtractor);
    if (detections.isEmpty()) {
      return;
    }
    Inject inject = executionContext.inject();
    recordWithRetry(TxCtx.forTenant(inject.getTenant().getId()), inject, detections);
  }

  // Each attempt runs in its own REQUIRES_NEW transaction, so a failed one leaves the next clean
  private List<Finding> recordWithRetry(
      TxCtx ctx, Inject inject, List<DetectedFinding> detections) {
    List<DetectedFinding> recordable = withoutTooLongValues(inject, detections);
    try {
      return findingRecordingService.recordFindingsByInject(ctx, inject, recordable);
    } catch (DataIntegrityViolationException concurrentBatch) {
      return findingRecordingService.recordFindingsByInject(ctx, inject, recordable);
    }
  }

  // One displayed value over the limit would fail the insert of every finding of the inject
  private static List<DetectedFinding> withoutTooLongValues(
      Inject inject, List<DetectedFinding> detections) {
    return detections.stream()
        .filter(
            detection -> {
              String displayed =
                  SensitiveValueMaskingUtils.maskIfNeededFailClosed(
                      detection.type(), detection.value());
              int bytes = displayed.getBytes(StandardCharsets.UTF_8).length;
              if (bytes <= MAX_VALUE_BYTES) {
                return true;
              }
              log.warn(
                  "Skipping {} finding of inject {}: displayed value of {} bytes, over {} bytes",
                  detection.type(),
                  inject.getId(),
                  bytes,
                  MAX_VALUE_BYTES);
              return false;
            })
        .toList();
  }

  private List<DetectedFinding> toAgentDetections(
      JsonNode structuredOutputNode,
      Agent agent,
      Map<String, Endpoint> valueTargetedAssetsMap,
      ContractOutputContext contractOutputContext,
      Predicate<JsonNode> validator,
      Function<JsonNode, String> valueExtractor) {
    if (!structuredOutputNode.isArray()) {
      log.debug("Skipping agent findings: structuredOutputNode is not an array");
      return List.of();
    }
    List<DetectedFinding> detections = new ArrayList<>();
    for (JsonNode node : structuredOutputNode) {
      if (!validator.test(node)) {
        log.error("Validation failed for node: {}", node);
        continue;
      }
      String value = valueExtractor.apply(node);
      if (!hasText(value)) {
        log.warn("Skipping {} finding without value: {}", contractOutputContext.type(), node);
        continue;
      }
      resolveAssetFromStructuredOutput(node, valueTargetedAssetsMap, agent)
          .ifPresentOrElse(
              asset ->
                  detections.add(
                      detection(contractOutputContext, value, new AssetLocation(asset.getId()))),
              () -> log.warn("Finding dropped: No asset match for host in {}", node));
    }
    return detections;
  }

  private Optional<Asset> resolveAssetFromStructuredOutput(
      JsonNode structuredOutput, Map<String, Endpoint> valueTargetedAssetsMap, Agent sourceAgent) {
    if (valueTargetedAssetsMap.isEmpty() || !structuredOutput.has(HOST)) {
      return Optional.of(sourceAgent.getAsset());
    }

    String host = structuredOutput.get(HOST).asText();
    return valueTargetedAssetsMap.keySet().stream()
        .filter(host::contains)
        .findFirst()
        .map(valueTargetedAssetsMap::get);
  }

  // One detection per location of each valid entry
  private List<DetectedFinding> toInjectorDetections(
      JsonNode structuredOutputNode,
      ContractOutputContext contractOutputContext,
      Predicate<JsonNode> validator,
      Function<JsonNode, String> valueExtractor,
      Function<JsonNode, List<LocationIdentity>> locationExtractor) {
    List<JsonNode> nodes =
        contractOutputContext.isMultiple() && structuredOutputNode.isArray()
            ? StreamSupport.stream(structuredOutputNode.spliterator(), false).toList()
            : List.of(structuredOutputNode);
    List<DetectedFinding> detections = new ArrayList<>();
    for (JsonNode node : nodes) {
      if (!validator.test(node)) {
        log.warn("Skipping malformed {} finding: {}", contractOutputContext.type(), node);
        continue;
      }
      String value = valueExtractor.apply(node);
      if (!hasText(value)) {
        log.warn("Skipping {} finding without value: {}", contractOutputContext.type(), node);
        continue;
      }
      for (LocationIdentity location : locationExtractor.apply(node)) {
        detections.add(
            detection(contractOutputContext, value, location).toBuilder()
                .observedAt(observedAtOf(node))
                .observation(observationOf(node))
                .build());
      }
    }
    return detections;
  }

  /**
   * The source's own observation time of an output entry, null when absent or not ISO 8601 (the
   * inject's date is then used). A time without offset is read as UTC: Shodan writes its crawl
   * {@code timestamp} that way.
   */
  static Instant observedAtOf(JsonNode node) {
    JsonNode observedAt = node == null ? null : node.get(OBSERVED_AT);
    if (observedAt == null || !observedAt.isTextual() || !hasText(observedAt.asText())) {
      return null;
    }
    String text = observedAt.asText().strip();
    try {
      return OffsetDateTime.parse(text).toInstant();
    } catch (DateTimeParseException withoutOffset) {
      try {
        return LocalDateTime.parse(text).toInstant(ZoneOffset.UTC);
      } catch (DateTimeParseException notIso) {
        log.warn("Ignoring {} that is not ISO 8601: {}", OBSERVED_AT, text);
        return null;
      }
    }
  }

  /** How an output entry was observed: passive only when it says so. */
  static FindingObservation observationOf(JsonNode node) {
    JsonNode observation = node == null ? null : node.get(OBSERVATION);
    return FindingObservation.fromOutput(
        observation == null || !observation.isTextual() ? null : observation.asText());
  }

  private static DetectedFinding detection(
      ContractOutputContext contractOutputContext, String value, LocationIdentity location) {
    return DetectedFinding.builder()
        .type(contractOutputContext.type())
        .value(value)
        .field(contractOutputContext.key())
        .name(contractOutputContext.name())
        .location(location)
        .tagIds(new HashSet<>(Arrays.asList(contractOutputContext.tagIds())))
        .build();
  }

  /**
   * The number of findings per type label under the filters and the text search of the input, its
   * type filter left out: the findings sidebar counts what each type would show, so a checked type
   * does not hide the others. The findings are matched like {@link #searchFindings}.
   */
  @Transactional(readOnly = true)
  public Map<String, Long> countFindingsByType(
      @NotNull final SearchPaginationInput searchPaginationInput) {
    SearchPaginationInput input =
        this.assetGroupFilterResolver.resolve(withoutFilter(searchPaginationInput, TYPE_FILTER));
    Specification<Finding> matching =
        FindingSpecification.matching(
            FilterUtilsJpa.<Finding>computeFilterGroupJpa(input.getFilterGroup())
                .and(FindingSpecification.textSearch(input.getTextSearch())));

    CriteriaBuilder cb = this.entityManager.getCriteriaBuilder();
    CriteriaQuery<Tuple> query = cb.createTupleQuery();
    Root<Finding> finding = query.from(Finding.class);
    Path<ContractOutputType> type = finding.get("type");
    jakarta.persistence.criteria.Predicate predicate = matching.toPredicate(finding, query, cb);
    if (predicate != null) {
      query.where(predicate);
    }
    query.multiselect(type, cb.count(finding)).groupBy(type);

    Map<String, Long> counts = new LinkedHashMap<>();
    for (Tuple row : this.entityManager.createQuery(query).getResultList()) {
      counts.put(row.get(0, ContractOutputType.class).getLabel(), row.get(1, Long.class));
    }
    return counts;
  }

  /** The number of findings per asset id, for the XTM counterpart lookup facts. */
  public List<FindingCountRow> countFindingsByAssetIdIn(Collection<String> assetIds) {
    return findingRepository.countFindingsByAssetIdIn(assetIds);
  }

  /**
   * The number of findings and affected assets per CVE id, for the XTM counterpart lookup facts.
   */
  public List<FindingCountRow> countCveFindingsByIdIn(Collection<String> cveIds) {
    return findingRepository.countCveFindingsByIdIn(cveIds);
  }
}
