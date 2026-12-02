package io.openaev.database.specification;

import io.openaev.database.model.AsmFinding;
import jakarta.validation.constraints.NotNull;
import org.springframework.data.jpa.domain.Specification;

public class AsmFindingSpecification {

  private AsmFindingSpecification() {}

  public static Specification<AsmFinding> ofAsset(@NotNull final String assetId) {
    return (root, query, cb) -> cb.equal(root.get("asset").get("id"), assetId);
  }
}
