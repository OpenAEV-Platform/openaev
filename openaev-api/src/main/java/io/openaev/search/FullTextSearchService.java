package io.openaev.search;

import static io.openaev.search.SearchableClass.DESCRIPTION;
import static io.openaev.search.SearchableClass.EMAIL;
import static io.openaev.search.SearchableClass.NAME;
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
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.annotation.PostConstruct;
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
                    User.class,
                    userRepository,
                    searchCapability(ResourceType.USER),
                    EMAIL,
                    null,
                    Set.of(),
                    new UserSearchScope()),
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
    Map<String, User> rights =
        filterAllowedTenants(
            rightsInEachTenant(ctx, userService.currentUser()), searchable, this::canSearch);
    Specification<T> readable = readableInScope(rights, searchable);
    if (readable == null) {
      return generateEmptyResult(searchPaginationInput);
    }

    String finalSearchTerm = getFinalSearchTerm(searchPaginationInput.getTextSearch());
    Specification<T> specs =
        SpecificationUtils.<T>fullTextSearch(finalSearchTerm, searchable.searchAttributes())
            .and(readable)
            .and(
                searchable
                    .scope()
                    .computeFilterGroup(
                        searchPaginationInput.getFilterGroup(), List.copyOf(rights.keySet())));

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
    Specification<T> readable =
        readableInScope(filterAllowedTenants(rights, searchable, this::canCount), searchable);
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
   * The caller's rights in the tenants of {@code rightsByTenant} where {@code allowed} holds for
   * {@code searchable}, in the same order.
   */
  private static <T extends Base> Map<String, User> filterAllowedTenants(
      Map<String, User> rightsByTenant,
      SearchableClass<T> searchable,
      BiPredicate<User, SearchableClass<T>> allowed) {
    Map<String, User> allowedRights = new LinkedHashMap<>();
    rightsByTenant.forEach(
        (tenantId, rights) -> {
          if (allowed.test(rights, searchable)) {
            allowedRights.put(tenantId, rights);
          }
        });
    return allowedRights;
  }

  /**
   * The rows of {@code searchable} the caller reads, in each tenant of {@code rightsByTenant}: the
   * rows of that tenant, filtered by the caller's rights there. Null when the map names no tenant,
   * or when the class has no scope.
   */
  private <T extends Base> Specification<T> readableInScope(
      Map<String, User> rightsByTenant, SearchableClass<T> searchable) {
    SearchScope<T> scope = searchable.scope();
    if (scope == null) {
      return null;
    }
    Specification<T> readable = null;
    for (Map.Entry<String, User> tenantRights : rightsByTenant.entrySet()) {
      String tenantId = tenantRights.getKey();
      User rights = tenantRights.getValue();
      Specification<T> inTenant =
          SpecificationUtils.<T>hasGrantAccess(
                  rights.getId(),
                  rights.isAdminOrBypass(),
                  rights.getCapabilities().contains(searchable.capability()),
                  Grant.GRANT_TYPE.OBSERVER,
                  tenantId)
              .and(scope.filterByTenant(tenantId));
      readable = readable == null ? inTenant : readable.or(inTenant);
    }
    return readable;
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
