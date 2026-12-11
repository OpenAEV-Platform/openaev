package io.openaev.rest.finding;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Filters.FilterOperator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FindingAssetGroupFilterResolverTest {

  @Test
  @DisplayName("contains and eq on asset groups become an exact match on the member ids (#10346)")
  void given_containsOrEq_should_matchMemberIdsExactly() {
    assertThat(FindingAssetGroupFilterResolver.assetsOperator(FilterOperator.contains))
        .isEqualTo(FilterOperator.eq);
    assertThat(FindingAssetGroupFilterResolver.assetsOperator(FilterOperator.eq))
        .isEqualTo(FilterOperator.eq);
  }

  @Test
  @DisplayName("not_eq on asset groups stays a none-of-these-members match")
  void given_notEq_should_stayNotEq() {
    assertThat(FindingAssetGroupFilterResolver.assetsOperator(FilterOperator.not_eq))
        .isEqualTo(FilterOperator.not_eq);
  }
}
