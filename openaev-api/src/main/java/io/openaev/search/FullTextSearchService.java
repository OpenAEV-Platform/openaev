package io.openaev.search;

import static io.openaev.search.SearchableClass.DESCRIPTION;
import static io.openaev.search.SearchableClass.EMAIL;
import static io.openaev.search.SearchableClass.NAME;
import static io.openaev.utils.FilterUtilsJpa.computeFilterGroupJpa;
import static io.openaev.utils.TxCtxScopeUtils.tenantIdsFromHTTPCtx;
import static io.openaev.utils.pagination.PaginationUtils.buildPageable;
import static io.openaev.utils.pagination.SortUtilsRuntime.toSortRuntime;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;
import static org.springframework.util.StringUtils.hasText;

import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.*;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.database.specification.TenantSpecification;
import io.openaev.database.specification.UserSpecification;
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.criteria.Join;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class FullTextSearchService {

  private final AssetRepository assetRepository;
  private final AssetGroupRepository assetGroupRepository;
  private final UserRepository userRepository;
  private final TeamRepository teamRepository;
  private final OrganizationRepository organizationRepository;
  private final ScenarioRepository scenarioRepository;
  private final ExerciseRepository exerciseRepository;
  private final UserService userService;
  private final PermissionService permissionService;
  private final FullTextSearchQuery fullTextSearchQuery;

  /** The filters of a user that name rows of another table, with the collection they range over. */
  private static final Map<String, String> USER_LINK_FILTERS =
      Map.of("user_tags", "tags", "user_teams", "teams");

  private Map<Class<? extends Base>, SearchableClass<? extends Base>> searchableClasses;

  @PostConstruct
  public void init() {
    this.searchableClasses =
        Stream.of(
                new SearchableClass<>(
                    Asset.class,
                    assetRepository,
                    searchCapability(ResourceType.ASSET),
                    NAME,
                    DESCRIPTION,
                    // Security platforms share the assets table but have their own page
                    Set.of(SecurityPlatform.class)),
                new SearchableClass<>(
                    AssetGroup.class,
                    assetGroupRepository,
                    searchCapability(ResourceType.ASSET_GROUP),
                    NAME,
                    DESCRIPTION),
                new SearchableClass<>(
                    User.class, userRepository, searchCapability(ResourceType.USER), EMAIL, null),
                new SearchableClass<>(
                    Team.class,
                    teamRepository,
                    searchCapability(ResourceType.TEAM),
                    NAME,
                    DESCRIPTION),
                new SearchableClass<>(
                    Organization.class,
                    organizationRepository,
                    searchCapability(ResourceType.ORGANIZATION),
                    NAME,
                    DESCRIPTION),
                new SearchableClass<>(
                    Scenario.class,
                    scenarioRepository,
                    searchCapability(ResourceType.SCENARIO),
                    NAME,
                    DESCRIPTION),
                new SearchableClass<>(
                    Exercise.class,
                    exerciseRepository,
                    searchCapability(ResourceType.SIMULATION),
                    NAME,
                    DESCRIPTION))
            .collect(toMap(SearchableClass::clazz, identity()));

    searchableClasses.values().forEach(fullTextSearchQuery::validateAttributes);
  }

  private static Capability searchCapability(ResourceType resourceType) {
    return Capability.of(resourceType, Action.SEARCH).orElse(Capability.BYPASS);
  }

  private PageImpl<FullTextSearchResult> generateEmptyResult(
      final SearchPaginationInput searchPaginationInput) {
    Pageable pageable =
        PageRequest.of(
            searchPaginationInput.getPage(),
            searchPaginationInput.getSize(),
            toSortRuntime(searchPaginationInput.getSorts()));
    return new PageImpl<>(Collections.emptyList(), pageable, 0);
  }

  public Page<FullTextSearchResult> fullTextSearch(
      final TxCtx ctx,
      @NotBlank final Class<?> clazz,
      @NotNull final SearchPaginationInput searchPaginationInput) {
    if (!hasText(searchPaginationInput.getTextSearch())) {
      return generateEmptyResult(searchPaginationInput);
    }

    SearchableClass<? extends Base> searchable =
        this.searchableClasses.values().stream()
            .filter(s -> s.clazz().isAssignableFrom(clazz))
            .findFirst()
            .orElseThrow(
                () -> new IllegalArgumentException(clazz + " is not handle by full text search"));

    return search(ctx, searchable, searchPaginationInput);
  }

  private <T extends Base> Page<FullTextSearchResult> search(
      TxCtx ctx, SearchableClass<T> searchable, SearchPaginationInput searchPaginationInput) {
    Map<String, User> rights = rightsInEachTenant(ctx, userService.currentUser());
    Specification<T> readable = readableInScope(rights, searchable, this::canSearch);
    if (readable == null) {
      return generateEmptyResult(searchPaginationInput);
    }

    String finalSearchTerm = getFinalSearchTerm(searchPaginationInput.getTextSearch());
    Specification<T> specs =
        SpecificationUtils.<T>fullTextSearch(finalSearchTerm, searchable.searchAttributes())
            .and(readable)
            .and(filtersInScope(rights, searchable, searchPaginationInput.getFilterGroup()))
            .and(joinsInScope(rights, searchable));

    return fullTextSearchQuery.findResults(
        searchable, specs, buildPageable(searchPaginationInput, searchable.clazz()));
  }

  /**
   * Perform a full text search on all classes and only return the counts for each class. To get the
   * results, use the {@link #fullTextSearch(TxCtx, Class, SearchPaginationInput)}
   *
   * @param searchTerm the search term to use
   * @return a map of class type to the count of results for that class, for the classes the caller
   *     can count in at least one tenant of the request scope
   */
  public Map<Class<? extends Base>, FullTextSearchCountResult> fullTextSearch(
      final TxCtx ctx, @Nullable final String searchTerm) {
    if (!hasText(searchTerm)) {
      return searchableClasses.keySet().stream()
          .collect(toMap(identity(), c -> new FullTextSearchCountResult(c.getSimpleName(), 0L)));
    }

    String finalSearchTerm = getFinalSearchTerm(searchTerm);
    Map<String, User> rights = rightsInEachTenant(ctx, userService.currentUser());
    Map<Class<? extends Base>, FullTextSearchCountResult> counts = new HashMap<>();
    searchableClasses
        .values()
        .forEach(
            searchable -> {
              FullTextSearchCountResult count = count(rights, searchable, finalSearchTerm);
              if (count != null) {
                counts.put(searchable.clazz(), count);
              }
            });
    return counts;
  }

  /** The count of {@code searchable}, or null when the caller can count it in no tenant. */
  private <T extends Base> FullTextSearchCountResult count(
      Map<String, User> rights, SearchableClass<T> searchable, String finalSearchTerm) {
    Specification<T> readable = readableInScope(rights, searchable, this::canCount);
    if (readable == null) {
      return null;
    }
    long count =
        searchable
            .repository()
            .count(
                SpecificationUtils.<T>fullTextSearch(finalSearchTerm, searchable.searchAttributes())
                    .and(readable));
    return new FullTextSearchCountResult(searchable.clazz().getSimpleName(), count);
  }

  /** The caller's rights in each tenant of the request scope, built once for the request. */
  private Map<String, User> rightsInEachTenant(TxCtx ctx, User caller) {
    Map<String, User> rights = new LinkedHashMap<>();
    for (String tenantId : tenantIdsFromHTTPCtx(ctx)) {
      rights.put(tenantId, permissionService.rightsIn(caller, tenantId));
    }
    return rights;
  }

  /**
   * The rows of {@code searchable} the caller reads, in each tenant of the request scope where
   * {@code allowed} holds for its rights there: the rows of that tenant, filtered by those rights.
   * Null when it holds in no tenant of the scope, or when the scope names no tenant.
   */
  private <T extends Base> Specification<T> readableInScope(
      Map<String, User> rightsByTenant,
      SearchableClass<T> searchable,
      BiPredicate<User, SearchableClass<T>> allowed) {
    Specification<T> readable = null;
    for (Map.Entry<String, User> tenantRights : rightsByTenant.entrySet()) {
      String tenantId = tenantRights.getKey();
      User rights = tenantRights.getValue();
      if (!allowed.test(rights, searchable)) {
        continue;
      }
      Specification<T> membership = membershipIn(tenantId, searchable);
      if (membership == null) {
        continue;
      }
      Specification<T> inTenant =
          SpecificationUtils.<T>hasGrantAccess(
                  rights.getId(),
                  rights.isAdminOrBypass(),
                  rights.getCapabilities().contains(searchable.capability()),
                  Grant.GRANT_TYPE.OBSERVER,
                  tenantId)
              .and(membership);
      readable = readable == null ? inTenant : readable.or(inTenant);
    }
    return readable;
  }

  /**
   * The rows of {@code searchable} that belong to {@code tenantId}: the rows of the tenant for a
   * class with a tenant column, the members of the tenant for users. Null for any other class,
   * which has no rule to scope it and so answers nothing.
   */
  static <T extends Base> Specification<T> membershipIn(
      String tenantId, SearchableClass<T> searchable) {
    if (TenantBase.class.isAssignableFrom(searchable.clazz())) {
      return TenantSpecification.fromTenant(tenantId);
    }
    if (User.class.equals(searchable.clazz())) {
      return asUserSpecification(UserSpecification.inTenants(List.of(tenantId)));
    }
    return null;
  }

  /**
   * The conditions on the joins a filter opens and on the join of the tags of a result, to apply
   * after the filters: the organizations and tags of a user are those of the tenants of the scope
   * where the caller may search. It relies on the result query opening the tags join first.
   */
  private <T extends Base> Specification<T> joinsInScope(
      Map<String, User> rightsByTenant, SearchableClass<T> searchable) {
    if (!User.class.equals(searchable.clazz())) {
      return Specification.unrestricted();
    }
    List<String> tenantIds = tenantsWhereSearchAllowed(rightsByTenant, searchable);
    return asUserSpecification(
        UserSpecification.organizationsInTenants(tenantIds)
            .and(UserSpecification.tagsInTenants(tenantIds)));
  }

  private <T extends Base> List<String> tenantsWhereSearchAllowed(
      Map<String, User> rightsByTenant, SearchableClass<T> searchable) {
    return rightsByTenant.entrySet().stream()
        .filter(entry -> canSearch(entry.getValue(), searchable))
        .map(Map.Entry::getKey)
        .toList();
  }

  /**
   * The specification of the filter group, in its mode. The filters on the tags and the teams of a
   * user match only the rows of those tenants where the caller may search users; every other filter
   * is computed by the shared filter utilities.
   */
  private <T extends Base> Specification<T> filtersInScope(
      Map<String, User> rightsByTenant,
      SearchableClass<T> searchable,
      @Nullable Filters.FilterGroup filterGroup) {
    if (!User.class.equals(searchable.clazz()) || Filters.isEmptyFilterGroup(filterGroup)) {
      return computeFilterGroupJpa(filterGroup);
    }
    List<String> tenantIds = tenantsWhereSearchAllowed(rightsByTenant, searchable);
    List<Specification<User>> specifications =
        filterGroup.getFilters().stream()
            .map(
                filter ->
                    filter == null
                        ? matchAll()
                        : USER_LINK_FILTERS.containsKey(filter.getKey())
                            ? UserSpecification.linkFilterInTenants(
                                tenantIds,
                                filter,
                                USER_LINK_FILTERS.get(filter.getKey()),
                                FullTextSearchService::userFilter)
                            : userFilter(filter, new HashMap<>()))
            .toList();
    return asUserSpecification(
        Filters.FilterMode.or.equals(filterGroup.getMode())
            ? Specification.anyOf(specifications)
            : Specification.allOf(specifications));
  }

  /** The specification of an absent filter, as the shared filter utilities compute it. */
  @SuppressWarnings("unchecked")
  private static Specification<User> matchAll() {
    return (Specification<User>) FilterUtilsJpa.EMPTY_SPECIFICATION;
  }

  /** One filter by the shared filter utilities, reusing the given joins. */
  private static Specification<User> userFilter(
      Filters.Filter filter, Map<String, Join<Base, Base>> joins) {
    return FilterUtilsJpa.computeFilterGroupJpa(
        new Filters.FilterGroup(Filters.FilterMode.and, List.of(filter)), joins);
  }

  // The callers above have checked that T is User, the only type of the specification.
  @SuppressWarnings("unchecked")
  private static <T extends Base> Specification<T> asUserSpecification(
      Specification<User> specification) {
    return (Specification<T>) specification;
  }

  /** Whether the caller, with {@code rights}, may search {@code searchable}. */
  private <T extends Base> boolean canSearch(User rights, SearchableClass<T> searchable) {
    Capability capability = searchable.capability();
    return rights.isAdminOrBypass()
        || capability == Capability.BYPASS
        || searchable.clazz().getAnnotation(Grantable.class) != null
        || rights.getCapabilities().contains(Capability.BYPASS)
        || rights.getCapabilities().contains(capability);
  }

  /** Whether the caller, with {@code rights}, may count {@code searchable}. */
  private <T extends Base> boolean canCount(User rights, SearchableClass<T> searchable) {
    return rights.isAdminOrBypass()
        || rights.getCapabilities().contains(searchable.capability())
        || Capability.BYPASS.equals(searchable.capability());
  }

  private static String getFinalSearchTerm(String searchTerm) {
    return Arrays.stream(searchTerm.split(" "))
        .map(s -> "(" + s + ":*)")
        .collect(Collectors.joining(" & "));
  }

  public List<String> getAllowedClass() {
    return this.searchableClasses.keySet().stream().map(Class::getName).toList();
  }
}
