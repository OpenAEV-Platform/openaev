package io.openaev.database.repository;

import io.openaev.database.model.FindingOccurrence;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface FindingOccurrenceRepository
    extends JpaRepository<FindingOccurrence, String>, JpaSpecificationExecutor<FindingOccurrence> {

  /** Ids of the given findings that already have an occurrence on the inject. */
  // The join on the finding is what scopes the read: finding_occurrences has no tenant of its own
  @Query(
      "SELECT f.id FROM FindingOccurrence o JOIN o.finding f"
          + " WHERE o.inject.id = :injectId AND f.id IN :findingIds")
  List<String> findFindingIdsWithOccurrenceOnInject(
      @Param("injectId") String injectId, @Param("findingIds") Collection<String> findingIds);

  // The join on the finding is what scopes the read: finding_occurrences has no tenant of its own
  @Query(
      "SELECT o FROM FindingOccurrence o JOIN o.finding f"
          + " WHERE f.id = :findingId AND o.inject.id = :injectId")
  Optional<FindingOccurrence> findByFindingIdAndInjectId(
      @Param("findingId") String findingId, @Param("injectId") String injectId);

  // The join on the finding is what scopes the read: finding_occurrences has no tenant of its own
  @Query(
      "SELECT o FROM FindingOccurrence o JOIN FETCH o.finding f"
          + " WHERE o.inject.exercise.id = :simulationId")
  List<FindingOccurrence> findAllBySimulationId(@Param("simulationId") String simulationId);

  // The join on the finding is what scopes the read: finding_occurrences has no tenant of its own
  @Query("SELECT o FROM FindingOccurrence o JOIN FETCH o.finding f WHERE o.inject.id = :injectId")
  List<FindingOccurrence> findAllByInjectId(@Param("injectId") String injectId);

  /** The external occurrences of the findings with the given source key, in the tenant. */
  // The join on the finding is what scopes the read: finding_occurrences has no tenant of its own
  @Query(
      "SELECT o FROM FindingOccurrence o JOIN FETCH o.finding f"
          + " WHERE f.tenant.id = :tenantId AND o.source = :source"
          + " AND o.externalId IN :externalIds")
  List<FindingOccurrence> findExternal(
      @Param("tenantId") String tenantId,
      @Param("source") String source,
      @Param("externalIds") Collection<String> externalIds);

  /** Whether the finding still has an occurrence standing: an inject's, or one not withdrawn. */
  @Query(
      "SELECT COUNT(o) > 0 FROM FindingOccurrence o JOIN o.finding f"
          + " WHERE f.id = :findingId AND o.closedAt IS NULL")
  boolean hasStandingOccurrence(@Param("findingId") String findingId);

  // The join on the finding is what scopes the read: finding_occurrences has no tenant of its own
  @Query("SELECT COUNT(o) FROM FindingOccurrence o JOIN o.finding f WHERE f.id = :findingId")
  long countByFindingId(@Param("findingId") String findingId);
}
