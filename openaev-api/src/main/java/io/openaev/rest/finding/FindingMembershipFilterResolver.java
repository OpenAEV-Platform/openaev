package io.openaev.rest.finding;

import io.openaev.database.model.Filters;
import io.openaev.database.model.Filters.Filter;
import io.openaev.database.model.Filters.FilterGroup;
import io.openaev.database.model.Filters.FilterMode;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Rewrites the filters of a findings search on a group (asset group, team) into filters on the
 * members of that group, which a finding holds as a single value.
 */
abstract class FindingMembershipFilterResolver {

  /** The filter key rewritten. */
  protected abstract String key();

  /** The operators rewritten; a filter with another operator keeps its declared path. */
  protected abstract Set<FilterOperator> operators();

  /** The filters replacing one rewritten filter of a group combined with {@code groupMode}. */
  protected abstract List<Filter> rewrite(Filter filter, FilterMode groupMode);

  /** The same input with each rewritable filter replaced; the input itself is left unchanged. */
  public SearchPaginationInput resolve(final SearchPaginationInput input) {
    if (input == null || Filters.isEmptyFilterGroup(input.getFilterGroup())) {
      return input;
    }
    FilterGroup group = input.getFilterGroup();
    if (group.getFilters().stream().noneMatch(this::isRewritable)) {
      return input;
    }
    List<Filter> filters = new ArrayList<>();
    for (Filter filter : group.getFilters()) {
      if (isRewritable(filter)) {
        filters.addAll(rewrite(filter, group.getMode()));
      } else {
        filters.add(filter);
      }
    }
    return SearchPaginationInput.builder()
        .page(input.getPage())
        .size(input.getSize())
        .filterGroup(new FilterGroup(group.getMode(), filters))
        .textSearch(input.getTextSearch())
        .sorts(input.getSorts())
        .build();
  }

  private boolean isRewritable(final Filter filter) {
    return filter != null
        && key().equals(filter.getKey())
        && filter.getValues() != null
        && !filter.getValues().isEmpty()
        && operators().contains(filter.getOperator());
  }

  /**
   * An exact id filter on {@code memberKey}; with no member it matches the {@code noMember} id, so
   * a group with no member filters every finding out, not none.
   */
  protected static Filter membersFilter(
      final Filter source,
      final String memberKey,
      final FilterOperator operator,
      final Collection<String> memberIds,
      final String noMember) {
    return Filter.builder()
        .id(source.getId() != null ? source.getId() : UUID.randomUUID().toString())
        .key(memberKey)
        .mode(FilterMode.or)
        .operator(operator)
        .values(memberIds.isEmpty() ? List.of(noMember) : new ArrayList<>(memberIds))
        .build();
  }
}
