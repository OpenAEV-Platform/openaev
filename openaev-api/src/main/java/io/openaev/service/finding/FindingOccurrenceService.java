package io.openaev.service.finding;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;

import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingObservation;
import io.openaev.database.model.FindingOccurrence;
import io.openaev.database.model.Inject;
import io.openaev.database.raw.RawFindingSource;
import io.openaev.database.repository.FindingOccurrenceRepository;
import io.openaev.database.specification.FindingOccurrenceSpecification;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FindingOccurrenceService {

  private final FindingOccurrenceRepository findingOccurrenceRepository;

  /**
   * How a finding was observed on an inject: the source's own time for a passive lookup (null for
   * an active detection, whose time is the inject's date).
   */
  public record Observed(Instant observedAt, FindingObservation observation) {
    public static final Observed ACTIVE = new Observed(null, FindingObservation.ACTIVE);
  }

  /** When the inject was sent, now when it was not. */
  public static Instant occurrenceDate(Inject inject) {
    return Optional.ofNullable(inject.getSentAt()).orElseGet(Instant::now);
  }

  // -- SEARCH --

  @Transactional(readOnly = true)
  public Page<FindingOccurrence> searchOccurrences(
      String findingId, SearchPaginationInput searchPaginationInput) {
    return buildPaginationJPA(
        (specification, pageable) ->
            findingOccurrenceRepository.findAll(
                FindingOccurrenceSpecification.ofFinding(findingId).and(specification), pageable),
        searchPaginationInput,
        FindingOccurrence.class);
  }

  // -- CREATE --

  /**
   * Records the occurrence of each finding on the inject. A finding that already has one on this
   * inject keeps it, with its field: a repeated detection adds nothing.
   */
  @Transactional(rollbackFor = Exception.class)
  public List<FindingOccurrence> recordOccurrences(
      Inject inject, Instant date, List<Finding> findings, Map<String, String> fieldByFindingId) {
    return insertOccurrences(inject, date, findings, fieldByFindingId, Map.of());
  }

  /**
   * Same, with how each finding was observed (active when a finding is not in {@code
   * observedByFindingId}).
   */
  @Transactional(rollbackFor = Exception.class)
  public List<FindingOccurrence> recordOccurrences(
      Inject inject,
      Instant date,
      List<Finding> findings,
      Map<String, String> fieldByFindingId,
      Map<String, Observed> observedByFindingId) {
    return insertOccurrences(inject, date, findings, fieldByFindingId, observedByFindingId);
  }

  // Body of both recordOccurrences: a direct call between them would bypass the Spring proxy.
  private List<FindingOccurrence> insertOccurrences(
      Inject inject,
      Instant date,
      List<Finding> findings,
      Map<String, String> fieldByFindingId,
      Map<String, Observed> observedByFindingId) {
    Set<String> findingIdsWithOccurrence =
        new HashSet<>(
            findingOccurrenceRepository.findFindingIdsWithOccurrenceOnInject(
                inject.getId(), findings.stream().map(Finding::getId).toList()));
    List<FindingOccurrence> occurrences = new ArrayList<>();
    for (Finding finding : findings) {
      if (!findingIdsWithOccurrence.contains(finding.getId())) {
        occurrences.add(
            newOccurrence(
                finding,
                inject,
                date,
                fieldByFindingId.get(finding.getId()),
                observedByFindingId.getOrDefault(finding.getId(), Observed.ACTIVE)));
      }
    }
    return fromIterable(findingOccurrenceRepository.saveAll(occurrences));
  }

  // -- UPDATE --

  /**
   * Unlinks the occurrences from the simulation's injects: a reset simulation no longer shows its
   * findings until a new run records them again. The findings keep their history.
   */
  @Transactional(rollbackFor = Exception.class)
  public void detachFromSimulation(String simulationId) {
    detach(findingOccurrenceRepository.findAllBySimulationId(simulationId));
  }

  /**
   * Unlinks the occurrences from the inject: a relaunched inject shows only what it detects again.
   */
  @Transactional(rollbackFor = Exception.class)
  public void detachFromInject(String injectId) {
    detach(findingOccurrenceRepository.findAllByInjectId(injectId));
  }

  // -- READ --

  /** Returns the occurrence of a finding for one inject, if it was recorded. */
  @Transactional(readOnly = true)
  public Optional<FindingOccurrence> occurrence(String findingId, String injectId) {
    return findingOccurrenceRepository.findByFindingIdAndInjectId(findingId, injectId);
  }

  @Transactional(readOnly = true)
  public long countOccurrences(String findingId) {
    return findingOccurrenceRepository.countByFindingId(findingId);
  }

  /**
   * The injectors that detected each finding, in the order of their first detection. A finding with
   * no injector is left out of the map.
   */
  @Transactional(readOnly = true)
  public Map<String, List<RawFindingSource>> sourcesByFindingIds(Collection<String> findingIds) {
    if (findingIds.isEmpty()) {
      return Map.of();
    }
    return findingOccurrenceRepository.findSourcesByFindingIds(findingIds).stream()
        .collect(Collectors.groupingBy(RawFindingSource::getFindingId));
  }

  // -- PRIVATE --

  private void detach(List<FindingOccurrence> occurrences) {
    Instant now = Instant.now();
    for (FindingOccurrence occurrence : occurrences) {
      occurrence.setInject(null);
      // Re-feeds the finding's document, which lists the simulations of its occurrences
      occurrence.getFinding().setUpdateDate(now);
    }
    findingOccurrenceRepository.saveAll(occurrences);
  }

  private static FindingOccurrence newOccurrence(
      Finding finding, Inject inject, Instant date, String field, Observed observed) {
    FindingOccurrence occurrence = new FindingOccurrence();
    occurrence.setFinding(finding);
    occurrence.setInject(inject);
    occurrence.setField(field);
    occurrence.setDate(date);
    occurrence.setObservedAt(observed.observedAt());
    occurrence.setObservation(observed.observation());
    // Kept in sync so readers in the same session see it without a reload
    finding.getOccurrences().add(occurrence);
    return occurrence;
  }
}
