package io.openaev.search;

import static io.openaev.utils.FilterUtilsJpa.computeFilterGroupJpa;

import io.openaev.database.model.Base;
import io.openaev.database.model.Filters;
import java.util.List;
import javax.annotation.Nullable;
import org.springframework.data.jpa.domain.Specification;

/**
 * How the rows of a searchable class belong to the tenants of a request, and how the filters of a
 * search apply to the rows the class links to.
 */
@FunctionalInterface
interface SearchScope<T extends Base> {

  /**
   * @param tenantId a tenant of the request scope
   * @return the rows of the class that belong to {@code tenantId}
   */
  Specification<T> filterByTenant(String tenantId);

  /**
   * By default, the filter group as the shared filter utilities compute it.
   *
   * @param filterGroup the filters of the search, or null for none
   * @param tenantIds the tenants of the request scope where the caller may search the class
   * @return the specification of the filter group
   */
  default Specification<T> computeFilterGroup(
      @Nullable Filters.FilterGroup filterGroup, List<String> tenantIds) {
    return computeFilterGroupJpa(filterGroup);
  }
}
