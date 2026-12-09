package io.openaev.database.repository;

import io.openaev.database.model.FindingOccurrence;
import io.openaev.database.raw.RawFindingSource;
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

  // The join on the finding is what scopes the read: finding_occurrences has no tenant of its own
  @Query("SELECT COUNT(o) FROM FindingOccurrence o JOIN o.finding f WHERE f.id = :findingId")
  long countByFindingId(@Param("findingId") String findingId);

  /** The distinct injectors of the findings, each finding's in the order of first detection. */
  // The join on the finding is what scopes the read: finding_occurrences has no tenant of its own
  @Query(
      "SELECT f.id AS findingId, injector.id AS injectorId, injector.name AS injectorName,"
          + " injector.type AS injectorType"
          + " FROM FindingOccurrence o JOIN o.finding f JOIN o.inject i JOIN i.injector injector"
          + " WHERE f.id IN :findingIds"
          + " GROUP BY f.id, injector.id, injector.name, injector.type"
          + " ORDER BY MIN(o.date), injector.name")
  List<RawFindingSource> findSourcesByFindingIds(
      @Param("findingIds") Collection<String> findingIds);
}
