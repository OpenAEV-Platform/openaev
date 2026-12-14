package io.openaev.service;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.utils.OperationUtilsJpa.equalsTexts;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;

import io.openaev.api.asset.AssetOptionOutput;
import io.openaev.api.asset.dto.AssetBulkUpdateInput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetCategory;
import io.openaev.database.model.AssetType;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tag;
import io.openaev.database.repository.AssetRepository;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.database.specification.SpecificationUtils;
import io.openaev.rest.asset.form.AssetBulkProcessingInput;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.service.marking_definition.MarkingDefinitionService;
import io.openaev.service.utils.BulkDeleteExecutor;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

@RequiredArgsConstructor
@Service
public class AssetService {

  /** Ids per query in {@link #visibleAssetIds}: well under the bind-parameter limit. */
  private static final int VISIBLE_IDS_CHUNK = 1000;

  @PersistenceContext private EntityManager entityManager;

  private final AssetRepository assetRepository;
  private final SecurityPlatformRepository securityPlatformRepository;
  private final BulkDeleteExecutor bulkDeleteExecutor;
  private final TagRepository tagRepository;
  private final MarkingDefinitionService markingDefinitionService;

  public Asset asset(@NotBlank final String assetId) {
    return this.assetRepository
        .findById(assetId)
        .orElseThrow(() -> new ElementNotFoundException("Asset not found with id: " + assetId));
  }

  public List<Asset> assets(@NotNull final List<String> assetIds) {
    return fromIterable(this.assetRepository.findAllById(assetIds));
  }

  /** The assets among the given ids that belong to the given tenant. */
  public List<Asset> assets(@NotNull final List<String> assetIds, @NotBlank final String tenantId) {
    return this.assetRepository.findAllByIdInTenant(assetIds, tenantId);
  }

  /**
   * The ids, among {@code assetIds}, of the assets the current transaction can read: the tenant and
   * the reader's marking clearance apply, so an asset the reader is not cleared for is absent. One
   * query per chunk and no entity loaded, so a caller can ask about every asset a page names.
   */
  public Set<String> visibleAssetIds(@NotNull final Collection<String> assetIds) {
    Set<String> visible = new HashSet<>();
    List<String> distinct = assetIds.stream().filter(Objects::nonNull).distinct().toList();
    for (int from = 0; from < distinct.size(); from += VISIBLE_IDS_CHUNK) {
      List<String> chunk =
          distinct.subList(from, Math.min(from + VISIBLE_IDS_CHUNK, distinct.size()));
      visible.addAll(this.assetRepository.findIdsByIdIn(chunk));
    }
    return visible;
  }

  public List<Asset> assets() {
    return fromIterable(this.assetRepository.findAll());
  }

  /**
   * Resolve assets of any type (base Asset, Endpoint, SecurityPlatform) matching the given
   * specification. Used for dynamic asset group resolution, which must span every asset category -
   * not only endpoints - so that e.g. a {@code Category = AI_TARGET} group resolves its AI targets.
   */
  public List<Asset> assets(@NotNull final Specification<Asset> specification) {
    return fromIterable(this.assetRepository.findAll(specification));
  }

  /**
   * Paginated search over EVERY asset type (base Asset, Endpoint, SecurityPlatform, AI targets) for
   * the unified asset inventory. Queries the base {@code assets} table so all categories are
   * returned; filters/sorts must therefore reference base {@link Asset} attributes (endpoint-only
   * fields such as platform / arch live on the subclass and cannot be resolved on the base root).
   */
  public Page<Asset> searchAssets(
      @NotNull final TxCtx ctx, @NotNull final SearchPaginationInput searchPaginationInput) {
    // Security platforms have their own inventory and are excluded from this unified one.
    Specification<Asset> notSecurityPlatform =
        (root, query, cb) -> cb.notEqual(root.get("type"), AssetType.Values.SECURITY_PLATFORM_TYPE);
    return buildPaginationJPA(
        (Specification<Asset> specification, Pageable pageable) ->
            this.assetRepository.findAll(notSecurityPlatform.and(specification), pageable),
        searchPaginationInput,
        Asset.class,
        textSearch(ctx, searchPaginationInput.getTextSearch()));
  }

  /**
   * Delete any asset by id (endpoint, AI target, or any other category). Used by the unified asset
   * inventory so a single call handles every asset type. Security platforms are managed from their
   * dedicated area and never surface in the inventory, so they are rejected here.
   */
  public void deleteAsset(@NotBlank final String assetId) {
    Asset asset = asset(assetId);
    if (AssetType.Values.SECURITY_PLATFORM_TYPE.equals(asset.getType())) {
      throw new UnsupportedOperationException(
          "Security platforms must be deleted from their dedicated area");
    }
    this.assetRepository.delete(asset);
  }

  /**
   * Bulk delete of assets, either from an explicit list of ids or from a search input (select-all
   * with optional exclusions). Security platforms are always excluded from the deletion scope: they
   * are managed from their dedicated area and never surface in the unified inventory.
   *
   * <p>Deliberately NOT transactional as a whole: the scope is resolved in a short read
   * transaction, then assets are deleted in small independent chunks (with deadlock retry) so the
   * request never holds row locks against concurrent agent check-ins for its whole duration.
   *
   * @param input the bulk processing input (ids or search input, plus ids to ignore)
   * @return the ids of the deleted assets
   */
  public List<String> bulkDeleteAssets(
      final TxCtx ctx, @NotNull final AssetBulkProcessingInput input) {
    List<String> assetIdsToDelete = resolveBulkAssetIds(ctx, input);
    return bulkDeleteExecutor.deleteInChunks(
        ctx,
        "assets",
        assetIdsToDelete,
        chunk -> this.assetRepository.deleteAll(this.assetRepository.findAllById(chunk)));
  }

  /**
   * Bulk update of the classification of assets (category, subcategory, URL, criticality) and tag
   * addition, over the same selection as {@link #bulkDeleteAssets} (explicit ids, or the inventory
   * search input with exclusions; security platforms always out of scope).
   *
   * <p>A null attribute is left unchanged; tags are added to the existing ones. The subcategory is
   * validated against its category ({@link AssetCategorizationValidator}): with a subcategory the
   * category is required, so every selected asset ends with a consistent pair; with a category and
   * no subcategory, an asset whose current subcategory belongs to another category has it cleared.
   * Tag ids are resolved in the write tenant; an unknown one fails the whole call before any write.
   *
   * <p>Same chunked, non-request-wide transaction shape as the other bulk operations, so a large
   * selection never holds row locks for its whole duration.
   *
   * @param tenantId the tenant the tags are resolved in (the caller's write scope)
   * @return the ids of the updated assets
   */
  public List<String> bulkUpdateAssets(
      final TxCtx ctx, @NotBlank final String tenantId, @NotNull final AssetBulkUpdateInput input) {
    if (input.getCategory() == null
        && input.getSubcategory() == null
        && input.getUrl() == null
        && input.getCriticality() == null
        && input.getInternetFacing() == null
        && CollectionUtils.isEmpty(input.getTagIdsToAdd())) {
      throw new BadRequestException("Nothing to update: give at least one attribute");
    }
    if (input.getSubcategory() != null && input.getCategory() == null) {
      throw new BadRequestException("asset_subcategory requires asset_category");
    }
    AssetCategorizationValidator.validate(input.getCategory(), input.getSubcategory());

    Set<Tag> tagsToAdd =
        CollectionUtils.isEmpty(input.getTagIdsToAdd())
            ? Set.of()
            : bulkDeleteExecutor.resolveInTransaction(
                ctx,
                () -> {
                  Set<String> wanted = new HashSet<>(input.getTagIdsToAdd());
                  Set<Tag> found =
                      new HashSet<>(tagRepository.findAllByIdInTenant(wanted, tenantId));
                  if (found.size() != wanted.size()) {
                    throw new ElementNotFoundException(
                        "One or more tags not found in the current tenant");
                  }
                  return found;
                });

    List<String> assetIds = resolveBulkAssetIds(ctx, input);
    return bulkDeleteExecutor.processInChunks(
        ctx,
        "update",
        "assets",
        assetIds,
        chunk -> {
          List<Asset> assets = fromIterable(assetRepository.findAllById(chunk));
          for (Asset asset : assets) {
            applyBulkUpdate(asset, input, tagsToAdd);
          }
          assetRepository.saveAll(assets);
        });
  }

  private static void applyBulkUpdate(
      final Asset asset, final AssetBulkUpdateInput input, final Set<Tag> tagsToAdd) {
    if (input.getCategory() != null) {
      asset.setCategory(input.getCategory());
      if (input.getSubcategory() != null) {
        asset.setSubcategory(input.getSubcategory());
      } else if (asset.getSubcategory() != null
          && !asset.getSubcategory().getCategory().equals(input.getCategory())) {
        asset.setSubcategory(null);
      }
    }
    if (input.getUrl() != null) {
      asset.setUrl(StringUtils.trimToNull(input.getUrl()));
    }
    if (input.getCriticality() != null) {
      asset.setCriticality(input.getCriticality());
    }
    if (input.getInternetFacing() != null) {
      asset.setInternetFacing(input.getInternetFacing());
    }
    if (!tagsToAdd.isEmpty()) {
      Set<Tag> tags = asset.getTags() == null ? new HashSet<>() : new HashSet<>(asset.getTags());
      tags.addAll(tagsToAdd);
      asset.setTags(tags);
    }
  }

  /**
   * Resolves the ids of assets matched by a bulk selection (explicit ids, or a search input with
   * optional exclusions - the same select-all pattern as {@link #bulkDeleteAssets}), always
   * excluding security platforms. Shared by every bulk asset operation so the selection semantics -
   * including the explicit-ids-XOR-search-input validation - stay identical across them (today:
   * delete, bulk marking assignment, bulk update).
   *
   * <p>Resolved in a short read transaction (via {@code bulkDeleteExecutor}, despite the name a
   * generic chunked-operation helper) so the Hibernate tenant filter applies to the query.
   */
  public List<String> resolveBulkAssetIds(
      final TxCtx ctx, @NotNull final AssetBulkProcessingInput input) {
    if ((CollectionUtils.isEmpty(input.getAssetIdsToProcess())
            && input.getSearchPaginationInput() == null)
        || (!CollectionUtils.isEmpty(input.getAssetIdsToProcess())
            && input.getSearchPaginationInput() != null)) {
      throw new BadRequestException(
          "Either asset_ids_to_process or search_pagination_input must be provided, and not both at the same time");
    }
    return bulkDeleteExecutor.resolveInTransaction(
        ctx,
        () -> {
          Specification<Asset> specification;
          if (input.getSearchPaginationInput() != null) {
            // Same specification chain as the inventory search, so the bulk scope matches the list.
            specification =
                FilterUtilsJpa.<Asset>computeFilterGroupJpa(
                        input.getSearchPaginationInput().getFilterGroup())
                    .and(textSearch(ctx, input.getSearchPaginationInput().getTextSearch()));
          } else {
            specification = SpecificationUtils.hasIdIn(input.getAssetIdsToProcess());
          }
          if (!CollectionUtils.isEmpty(input.getAssetIdsToIgnore())) {
            List<String> idsToIgnore = input.getAssetIdsToIgnore();
            specification =
                specification.and((root, query, cb) -> cb.not(root.get("id").in(idsToIgnore)));
          }
          // Keep security platforms out of the bulk scope even when their ids are explicitly
          // provided.
          specification =
              specification.and(
                  (root, query, cb) ->
                      cb.notEqual(root.get("type"), AssetType.Values.SECURITY_PLATFORM_TYPE));
          // Project only the ids: loading full entities just to extract ids wastes memory at scale.
          return resolveAssetIds(specification);
        });
  }

  /**
   * The text search of the inventory: the {@code @Queryable(searchable = true)} attributes, or a
   * marking whose label contains the text. Shared by the list and the bulk selection so a
   * select-all acts on exactly the listed assets.
   */
  private Specification<Asset> textSearch(final TxCtx ctx, final String text) {
    Specification<Asset> searchable = computeSearchJpa(text);
    if (StringUtils.isBlank(text)) {
      return searchable;
    }
    List<String> markingIds = markingDefinitionService.findAssignableIdsByLabel(ctx, text);
    return markingIds.isEmpty() ? searchable : searchable.or(carriesAnyMarking(markingIds));
  }

  // The same predicate as the asset_markings filter with the eq operator.
  private static Specification<Asset> carriesAnyMarking(final List<String> markingIds) {
    return (root, query, cb) -> equalsTexts(root.get("markingIds"), cb, markingIds, String[].class);
  }

  // Criteria query selecting only the id column, via the Hibernate session so the tenant filter
  // still applies.
  private List<String> resolveAssetIds(final Specification<Asset> specification) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    CriteriaQuery<String> query = cb.createQuery(String.class);
    Root<Asset> root = query.from(Asset.class);
    query.select(root.get("id"));
    Predicate predicate = specification.toPredicate(root, query, cb);
    if (predicate != null) {
      query.where(predicate);
    }
    return entityManager.createQuery(query).getResultList();
  }

  public List<SecurityPlatform> securityPlatformsByIds(@NotNull final Set<String> ids) {
    return securityPlatformRepository.findAllByIds(ids);
  }

  public Iterable<Asset> assetFromIds(
      @NotNull final List<String> assetIds, @NotBlank final String ownerTenantId) {
    return this.assetRepository.findAllByIdInTenant(assetIds, ownerTenantId);
  }

  // -- OPTIONS --

  /**
   * Name-based filter options over the full asset inventory (every category except security
   * platforms). Findings can attach to any asset - not only endpoints - so filter builders (e.g.
   * notification trigger criteria on findings) must propose all of them. Each option carries the
   * asset category so pickers can group the inventory.
   */
  public List<AssetOptionOutput> getOptionsByName(final String searchText, Pageable pageable) {
    // A null bind breaks PostgreSQL type inference; an empty string matches every asset instead.
    String term = StringUtils.trimToEmpty(searchText);
    return this.assetRepository.findAllOptionsByName(term, pageable).stream()
        .map(
            i ->
                new AssetOptionOutput(
                    (String) i[0],
                    (String) i[1],
                    i[2] != null ? ((AssetCategory) i[2]).name() : null))
        .toList();
  }

  /**
   * Resolve filter option labels for a set of asset ids, whatever the asset category. Security
   * platforms are excluded, consistent with {@link #getOptionsByName(String, Pageable)}: they never
   * surface in the unified inventory options. Null or empty input resolves to an empty list (the
   * ids come straight from a request body that may be absent).
   */
  public List<FilterUtilsJpa.Option> getOptionsByIds(final List<String> ids) {
    if (CollectionUtils.isEmpty(ids)) {
      return List.of();
    }
    // instanceof rather than the discriminator string: it's read-only and not always hydrated.
    return fromIterable(this.assetRepository.findAllById(ids)).stream()
        .filter(a -> !(a instanceof SecurityPlatform))
        .map(a -> new FilterUtilsJpa.Option(a.getId(), a.getName()))
        .toList();
  }

  @Transactional
  public void saveAllAssets(List<Asset> assets) {
    // Improve perfs for save all
    for (int i = 0; i < assets.size(); i++) {
      assetRepository.save(assets.get(i));
      // Flush and clear the session every 50 (batch_size property) inserts
      if (i % 50 == 0) {
        entityManager.flush();
        entityManager.clear();
      }
    }
  }

  /**
   * The assets whose hostname is one of the given lower-case keys, read in the caller's transaction
   * so the tenant and marking scope applies. Used by the XTM counterpart lookup.
   */
  public List<Asset> findAllByHostnameIn(Collection<String> hostnames) {
    return assetRepository.findAllByHostnameIn(hostnames);
  }

  /** The assets of one tenant whose hostname is one of the given lower-case keys. */
  public List<Asset> findAllByTenantIdAndHostnameIn(String tenantId, Collection<String> hostnames) {
    return assetRepository.findAllByTenantIdAndHostnameIn(tenantId, hostnames);
  }
}
