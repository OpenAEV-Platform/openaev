package io.openaev.database.specification;

import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingOccurrence;
import jakarta.persistence.criteria.*;
import jakarta.validation.constraints.NotNull;
import java.util.function.BiFunction;
import org.springframework.data.jpa.domain.Specification;

public class FindingSpecification {

  private FindingSpecification() {}

  public static Specification<Finding> findFindingsForInject(@NotNull final String injectId) {
    return hasOccurrence(
        (occurrence, cb) -> cb.equal(occurrence.get("inject").get("id"), injectId));
  }

  public static Specification<Finding> findFindingsForSimulation(
      @NotNull final String simulationId) {
    return hasOccurrence(
        (occurrence, cb) ->
            cb.equal(occurrence.get("inject").get("exercise").get("id"), simulationId));
  }

  public static Specification<Finding> findFindingsForScenario(@NotNull final String scenarioId) {
    return hasOccurrence(
        (occurrence, cb) ->
            cb.equal(
                occurrence.get("inject").get("exercise").get("scenario").get("id"), scenarioId));
  }

  /**
   * Applies the search filters and the text search in a subquery. They can go through a to-many
   * path (occurrences, assets, asset groups): joined on the root, a finding matching through
   * several rows would come back once per row, and be counted as many times.
   */
  public static Specification<Finding> matching(Specification<Finding> filters) {
    return matching(Specification.unrestricted(), filters);
  }

  /**
   * {@link #matching(Specification)} with the scope (an inject, a simulation, a scenario, an
   * endpoint) applied INSIDE the subquery as well, so the filters and the text search are only
   * evaluated over the findings of the scope, not over the whole tenant (#10292, #10293). With no
   * filter and no text search, the scope alone applies.
   */
  public static Specification<Finding> matching(
      Specification<Finding> scope, Specification<Finding> filters) {
    return (root, query, cb) -> {
      Subquery<String> matches = query.subquery(String.class);
      Root<Finding> candidate = matches.from(Finding.class);
      Predicate predicate = filters.toPredicate(candidate, query, cb);
      if (predicate == null) {
        return scope.toPredicate(root, query, cb);
      }
      Predicate inScope = scope.toPredicate(candidate, query, cb);
      matches
          .select(candidate.get("id"))
          .where(inScope == null ? predicate : cb.and(inScope, predicate));
      return root.get("id").in(matches);
    };
  }

  /**
   * The text search of a finding: its displayed value and its name, or the field, inject title,
   * simulation name or scenario name of one of its occurrences - the searchable properties of
   * {@link Finding} (FindingSearchablePropertiesTest pins them). The cleartext value is never read
   * (ADR-017).
   *
   * <p>The occurrence context is one correlated EXISTS. The generic text search joins each
   * occurrence path on its own, four LEFT joins of the to-many occurrences per finding, whose row
   * product made every text search on a few thousand findings run past 30 s (#10292, #10293).
   */
  public static Specification<Finding> textSearch(final String text) {
    return (root, query, cb) -> {
      if (text == null || text.isBlank()) {
        return null;
      }
      String pattern = "%" + escapeLike(text.toLowerCase()) + "%";

      Subquery<Integer> context = query.subquery(Integer.class);
      Root<FindingOccurrence> occurrence = context.from(FindingOccurrence.class);
      From<?, ?> inject = occurrence.join("inject", JoinType.LEFT);
      From<?, ?> simulation = inject.join("exercise", JoinType.LEFT);
      From<?, ?> scenario = simulation.join("scenario", JoinType.LEFT);
      context
          .select(cb.literal(1))
          .where(
              cb.equal(occurrence.get("finding"), root),
              cb.or(
                  contains(cb, occurrence.get("field"), pattern),
                  contains(cb, inject.get("title"), pattern),
                  contains(cb, simulation.get("name"), pattern),
                  contains(cb, scenario.get("name"), pattern)));

      return cb.or(
          contains(cb, root.get("valueDisplay"), pattern),
          contains(cb, root.get("name"), pattern),
          cb.exists(context));
    };
  }

  private static final char LIKE_ESCAPE = '\\';

  /** User text must match literally: "_" and "%" are LIKE wildcards. */
  private static String escapeLike(String text) {
    return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  private static Predicate contains(CriteriaBuilder cb, Path<?> path, String pattern) {
    return cb.like(cb.lower(path.as(String.class)), pattern, LIKE_ESCAPE);
  }

  // EXISTS rather than a join: a finding with several occurrences in the scope stays one row.
  private static Specification<Finding> hasOccurrence(
      BiFunction<Root<FindingOccurrence>, CriteriaBuilder, Predicate> condition) {
    return (root, query, cb) -> {
      Subquery<Integer> subquery = query.subquery(Integer.class);
      Root<FindingOccurrence> occurrence = subquery.from(FindingOccurrence.class);
      subquery
          .select(cb.literal(1))
          .where(cb.equal(occurrence.get("finding"), root), condition.apply(occurrence, cb));
      return cb.exists(subquery);
    };
  }

  public static Specification<Finding> findFindingsForEndpoint(@NotNull final String endpointId) {
    return (root, query, cb) -> cb.equal(root.get("location").get("asset").get("id"), endpointId);
  }
}
