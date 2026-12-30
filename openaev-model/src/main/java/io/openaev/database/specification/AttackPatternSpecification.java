package io.openaev.database.specification;

import io.openaev.database.model.AttackPattern;
import jakarta.annotation.Nullable;
import org.springframework.data.jpa.domain.Specification;

public class AttackPatternSpecification {

  public static Specification<AttackPattern> byName(@Nullable final String searchText) {
    return UtilsSpecification.byName(searchText, "name");
  }
}
