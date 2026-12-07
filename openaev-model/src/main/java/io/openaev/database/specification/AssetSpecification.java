package io.openaev.database.specification;

import io.openaev.database.model.Asset;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.constraints.NotEmpty;
import java.util.Collection;
import org.springframework.data.jpa.domain.Specification;

public class AssetSpecification {

  private AssetSpecification() {}

  /**
   * Matches the assets whose {@code marking_ids} hold at least one of the given marking definition
   * ids, through the same {@code array_position_wrapper} SQL function as the {@code asset_markings}
   * filter.
   */
  public static Specification<Asset> carriesAnyMarking(@NotEmpty Collection<String> markingIds) {
    return (root, query, criteriaBuilder) ->
        criteriaBuilder.or(
            markingIds.stream()
                .map(
                    markingId ->
                        criteriaBuilder.isNotNull(
                            criteriaBuilder.function(
                                "array_position_wrapper",
                                Integer.class,
                                root.get("markingIds"),
                                criteriaBuilder.literal(markingId))))
                .toArray(Predicate[]::new));
  }
}
