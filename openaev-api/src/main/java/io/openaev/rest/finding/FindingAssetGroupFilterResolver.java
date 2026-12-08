package io.openaev.rest.finding;

import io.openaev.database.model.Filters.Filter;
import io.openaev.database.model.Filters.FilterMode;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.service.AssetGroupService;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Rewrites a {@code finding_asset_groups} filter of a findings search into a {@code finding_asset}
 * filter on the members of the requested groups, static and dynamic.
 *
 * <p>The {@code finding_asset_groups} attribute is declared on the JPA path {@code
 * location.asset.assetGroups.id}, the static membership table: a finding on an asset that only
 * matches a dynamic group's filter was counted for that group on the finding detail and in the
 * search index (both read {@link io.openaev.database.model.AssetGroupMembershipResolver}) but
 * filtered out of the search (#9850). Resolving the group ids to member asset ids here makes the
 * search agree.
 *
 * <p>{@code contains} is what the asset group detail page sends. The rewritten filter is an exact
 * id match ({@code eq}, or {@code not_eq}), never {@code contains}: the member ids are exact ids,
 * and a {@code contains} on hundreds of them became one LIKE subquery per id (#10346). Other
 * operators ({@code empty}, {@code not_empty}) keep the static path.
 */
@Component
@RequiredArgsConstructor
public class FindingAssetGroupFilterResolver extends FindingMembershipFilterResolver {

  static final String ASSET_GROUPS_KEY = "finding_asset_groups";
  static final String ASSETS_KEY = "finding_asset";

  /** Matches no asset: a group with no member must filter every finding out, not none. */
  static final String NO_MEMBER = "__no_asset_group_member__";

  private final AssetGroupService assetGroupService;

  @Override
  protected String key() {
    return ASSET_GROUPS_KEY;
  }

  @Override
  protected Set<FilterOperator> operators() {
    return Set.of(FilterOperator.eq, FilterOperator.not_eq, FilterOperator.contains);
  }

  /**
   * "Any of these groups" (mode or, or a single group) is one filter on the union of their members.
   * "Every one of these groups" (mode and) is one filter per group, which the enclosing group can
   * only AND when its own mode is and; otherwise the filter is left on the static path.
   */
  @Override
  protected List<Filter> rewrite(final Filter filter, final FilterMode groupMode) {
    List<String> groupIds = filter.getValues();
    if (groupIds.size() == 1 || filter.getMode() == FilterMode.or) {
      return List.of(assetsFilter(filter, groupIds));
    }
    if (groupMode != FilterMode.and) {
      return List.of(filter);
    }
    return groupIds.stream().map(groupId -> assetsFilter(filter, List.of(groupId))).toList();
  }

  /** {@code not_eq} stays a "none of these assets"; {@code eq} and {@code contains} match ids. */
  static FilterOperator assetsOperator(final FilterOperator groupOperator) {
    return groupOperator == FilterOperator.not_eq ? FilterOperator.not_eq : FilterOperator.eq;
  }

  private Filter assetsFilter(final Filter filter, final List<String> groupIds) {
    return membersFilter(
        filter,
        ASSETS_KEY,
        assetsOperator(filter.getOperator()),
        this.assetGroupService.memberAssetIds(groupIds),
        NO_MEMBER);
  }
}
