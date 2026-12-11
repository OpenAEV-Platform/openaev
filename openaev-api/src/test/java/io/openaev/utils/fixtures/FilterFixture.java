package io.openaev.utils.fixtures;

import io.openaev.database.model.Filters;
import java.util.List;

/** Filters and filter groups sent as given, null fields included. */
public class FilterFixture {

  private FilterFixture() {}

  public static Filters.Filter getFilter(
      String key, Filters.FilterOperator operator, Filters.FilterMode mode, List<String> values) {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey(key);
    filter.setOperator(operator);
    filter.setMode(mode);
    filter.setValues(values);
    return filter;
  }

  public static Filters.FilterGroup getFilterGroup(
      Filters.FilterMode mode, List<Filters.Filter> filters) {
    Filters.FilterGroup group = new Filters.FilterGroup();
    group.setMode(mode);
    group.setFilters(filters);
    return group;
  }
}
