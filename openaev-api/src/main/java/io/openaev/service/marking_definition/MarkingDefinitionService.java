package io.openaev.service.marking_definition;

import static io.openaev.api.marking_definition.MarkingDefinitionMapper.toEntity;
import static io.openaev.database.specification.MarkingDefinitionSpecification.labelContains;
import static io.openaev.database.specification.MarkingDefinitionSpecification.tenantAndClearanceSpecification;
import static io.openaev.database.specification.MarkingDefinitionSpecification.tenantSpecification;
import static io.openaev.database.specification.MarkingDefinitionSpecification.typeSpecification;
import static io.openaev.service.marking_definition.MarkingDefinitionNormalizer.normalize;
import static io.openaev.utils.FilterUtilsJpa.computeFilterGroupJpa;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;

import io.openaev.annotation.AllowRawJdbc;
import io.openaev.api.marking_definition.form.MarkingDefinitionInput;
import io.openaev.config.AllTablesWithMarkingIds;
import io.openaev.config.cache.MarkingClearanceCacheManager;
import io.openaev.context.MarkingCtx;
import io.openaev.context.MarkingScopeSupplier;
import io.openaev.context.TxCtx;
import io.openaev.database.model.MarkingDefinition;
import io.openaev.database.model.MarkingDefinitionStixIds;
import io.openaev.database.model.User;
import io.openaev.database.repository.MarkingDefinitionRepository;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.TenantGroupService;
import io.openaev.service.import_report.RowImportResult;
import io.openaev.telemetry.metric_collectors.ActionMetricCollector;
import io.openaev.utils.TxCtxScopeUtils;
import io.openaev.utils.UploadedFileUtils;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
@AllowRawJdbc(
    reason =
        "delete-time scrub of marking_ids arrays across every marking-active table (§3.2 of"
            + " tech-design-option-c.md): the table names come from MarkedTables at runtime, so this"
            + " cannot be expressed through JPA/Specification. Safe without an explicit tenant filter:"
            + " a marking definition belongs to exactly one tenant, so its id can never appear in"
            + " another tenant's rows in the first place - the id itself is what scopes the update.")
public class MarkingDefinitionService {

  private static final long MAX_IMPORT_FILE_SIZE = 1024 * 1024;
  private static final List<String> IMPORT_FILE_EXTENSIONS = List.of("csv");
  public static final String DUPLICATE_ORDER_MESSAGE =
      "A marking definition with the same type and order already exists";
  private static final long ORDER_LOCK_NAMESPACE = 0x4D4B_0001L;

  private final MarkingDefinitionRepository repository;
  private final ActionMetricCollector actionMetricCollector;
  private final AllTablesWithMarkingIds allTablesWithMarkingIds;
  private final MarkingClearanceCacheManager markingClearanceCacheManager;
  private final MarkingScopeSupplier markingScopeSupplier;
  private final JdbcTemplate jdbcTemplate;
  private final TenantGroupService tenantGroupService;
  private final PreviewFeatureService previewFeatureService;
  private final Validator validator;
  private final EntityManager entityManager;

  // -- SEARCH --

  /**
   * Searches marking definitions within the current tenant scope.
   *
   * @param ctx transaction context containing tenant scope
   * @param searchPaginationInput pagination and filter criteria
   * @return page of matching marking definitions
   */
  @Transactional(readOnly = true)
  public Page<MarkingDefinition> search(
      @NotNull TxCtx ctx, @NotNull SearchPaginationInput searchPaginationInput) {
    Set<String> tenantIds = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    return buildPaginationJPA(
        (specification, pageable) -> findAllByTenantIds(tenantIds, specification, pageable),
        searchPaginationInput,
        MarkingDefinition.class);
  }

  /**
   * The ids of the definitions {@link #listAssignable} returns whose {@code TYPE:DEFINITION} label
   * contains the text, ignoring case. None while the MARKING preview feature is off: the UI then
   * shows no marking to search for.
   */
  @Transactional(readOnly = true)
  public List<String> findAssignableIdsByLabel(@NotNull TxCtx ctx, @NotBlank String text) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      return List.of();
    }
    return assignableSpecification(ctx)
        .map(specification -> repository.findAll(specification.and(labelContains(text))))
        .orElseGet(List::of)
        .stream()
        .map(MarkingDefinition::getId)
        .toList();
  }

  // -- READ --

  /**
   * Lists the marking definitions of the tenants in scope narrowed to what the caller is cleared
   * for - the same clearance {@link io.openaev.service.marking.MarkingEscalationValidator} enforces
   * when an assignment is actually attempted (cumulative per type: holding {@code TLP:AMBER} also
   * clears {@code TLP:GREEN} and {@code TLP:CLEAR}, see {@link
   * io.openaev.config.MarkingScopeResolver}). Serves both the assignment picker, which then only
   * offers what a submission is allowed to include, and the marking filter, where a definition
   * above the caller's clearance could only match rows they cannot see.
   *
   * <p>The clearance is {@link MarkingScopeSupplier#clearanceFor}, the union of the caller's
   * clearance in each tenant in scope. A definition belongs to exactly one tenant, so this is the
   * same set as resolving each tenant on its own. An assignment needs a single-tenant scope, in
   * which the union is that tenant's clearance.
   *
   * @param ctx transaction context containing tenant scope
   * @return marking definitions the caller is cleared for, ascending by order
   */
  @Transactional(readOnly = true)
  public List<MarkingDefinition> listAssignable(@NotNull TxCtx ctx) {
    return assignableSpecification(ctx)
        .map(
            markingDefinitionSpecification ->
                repository.findAll(markingDefinitionSpecification, Sort.by("order").ascending()))
        .orElseGet(List::of);
  }

  /**
   * The definitions of the given ids in the tenant, whatever the caller's clearance: the chaining
   * engine compares the markings of the data it consumed, it reveals none of them. An unknown or
   * deleted id is absent.
   */
  @Transactional(readOnly = true)
  public List<MarkingDefinition> findAllByIds(
      @NotNull Collection<String> ids, @NotNull String tenantId) {
    return repository.findAllByIdInTenant(ids, tenantId);
  }

  /**
   * Tells whether a marking definition is currently assigned, i.e. whether its id appears in the
   * {@code marking_ids} array of any row of any marked table, or granted to a group through {@code
   * groups_markings}.
   *
   * <p>A definition the caller is not cleared for is not found, as it is not revealed by {@link
   * #search} either.
   *
   * @param ctx transaction context containing tenant scope
   * @param markingDefinitionId identifier of the marking definition
   * @return {@code true} if at least one marked entity carries the definition or at least one group
   *     is granted it
   */
  @Transactional(readOnly = true)
  public boolean isAssigned(@NotNull TxCtx ctx, @NotBlank String markingDefinitionId) {
    MarkingDefinition existing = findByIdOrThrow(ctx, markingDefinitionId);
    assertClearedOrThrow(existing, markingScopeSupplier.clearanceFor(ctx));
    for (String table : allTablesWithMarkingIds.tableNames()) {
      Boolean assigned =
          jdbcTemplate.queryForObject(
              "SELECT EXISTS (SELECT 1 FROM "
                  + table
                  + " WHERE COALESCE(marking_ids, '{}'::text[]) @> ARRAY[?]::text[])",
              Boolean.class,
              markingDefinitionId);
      if (Boolean.TRUE.equals(assigned)) {
        return true;
      }
    }
    return Boolean.TRUE.equals(
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM groups_markings WHERE marking_id = ?)",
            Boolean.class,
            markingDefinitionId));
  }

  private MarkingDefinition findByIdOrThrow(
      @NotNull TxCtx ctx, @NotBlank String markingDefinitionId) {
    MarkingDefinition markingDefinition =
        repository
            .findById(markingDefinitionId)
            .orElseThrow(() -> new ElementNotFoundException("Marking definition not found"));
    Set<String> tenantIds = TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx);
    if (!tenantIds.contains(markingDefinition.getTenant().getId())) {
      throw new ElementNotFoundException("Marking definition not found");
    }
    return markingDefinition;
  }

  // Not found rather than forbidden: search does not reveal a definition above the caller's
  // clearance either, so a by-id call must not confirm it exists.
  private static void assertClearedOrThrow(MarkingDefinition definition, MarkingCtx clearance) {
    boolean cleared =
        switch (clearance) {
          case MarkingCtx.None ignored -> false;
          case MarkingCtx.Restricted restricted ->
              restricted.markingIds().contains(definition.getId());
          // Same defensive reading as tenantAndClearanceSpecification.
          case MarkingCtx.All ignored -> true;
        };
    if (!cleared) {
      throw new ElementNotFoundException("Marking definition not found");
    }
  }

  private boolean typeExists(String tenantId, String type) {
    return repository.exists(tenantSpecification(Set.of(tenantId)).and(typeSpecification(type)));
  }

  private void assertWithinOwnClearance(String tenantId, String type, int order, String userId) {
    clearanceOf(tenantId, userId).assertAllows(type, order);
  }

  // Create, update and import share it. The first admin is the only caller who holds every level.
  // Any other caller, even one cleared for every definition, is bounded by the current top of each
  // type.
  private Clearance clearanceOf(String tenantId, String userId) {
    if (User.ADMIN_UUID.equals(userId)) {
      return Clearance.everyLevel();
    }
    MarkingCtx clearance = markingClearanceCacheManager.findClearance(userId, tenantId);
    return Clearance.of(
        tenantAndClearanceSpecification(Set.of(tenantId), clearance)
            .map(held -> repository.findAll(held))
            .orElseGet(List::of));
  }

  // -- CREATE --

  /**
   * Creates a marking definition for a tenant after duplicate checks.
   *
   * <p>🔴 Evicts every cached clearance, for the same reason as an order change (see {@link
   * #update}): {@link MarkingClearanceCacheManager#findClearance} caches the <i>whole resolved
   * set</i>. The first admin's cached entry was resolved against the tenant's definitions as they
   * stood before this call, so it does not contain the new id — without the evict, they stay unable
   * to assign or read it until the TTL expires, even though they should see everything.
   *
   * <p>Refused above the caller's own clearance on its type, see {@link
   * io.openaev.service.marking.MarkingEscalationValidator#assertCanDefineMarking}, except for the
   * first definition of a type the tenant does not have yet: a new scale marks no row and clears no
   * group, so placing it discloses nothing.
   *
   * @param input create payload
   * @param tenantId tenant that owns the new row
   * @param userId the current user, whose clearance bounds the order
   * @return persisted marking definition
   */
  public MarkingDefinition create(
      @NotNull MarkingDefinitionInput input, @NotBlank String tenantId, @NotBlank String userId) {
    return create(input, tenantId, userId, null);
  }

  /**
   * Same as {@link #create(MarkingDefinitionInput, String, String)}, naming the definition with the
   * STIX id OpenCTI gave it (an import from OpenCTI). Without one, the id is derived from type and
   * definition as OpenCTI derives it. An id another definition of the tenant already carries is not
   * repeated: the new row is created without one rather than refused, as before the column existed.
   *
   * @param input create payload
   * @param tenantId tenant that owns the new row
   * @param userId the current user, whose clearance bounds the order
   * @param stixId the STIX id to keep, or {@code null} to derive it
   * @return persisted marking definition
   */
  public MarkingDefinition create(
      @NotNull MarkingDefinitionInput input,
      @NotBlank String tenantId,
      @NotBlank String userId,
      String stixId) {
    String type = normalize(input.type());
    String definition = normalize(input.definition());
    // Before every read: clearance and the order are checked on the state after a concurrent write.
    lockOrdersOf(tenantId, List.of(type));
    if (typeExists(tenantId, type)) {
      assertWithinOwnClearance(tenantId, type, input.order(), userId);
    }
    validateUniqueOrThrow(type, definition, tenantId, null);
    validateUniqueOrderOrThrow(type, input.order(), tenantId, null);
    String freeStixId =
        freeStixIdOrNull(
            stixId != null ? stixId : MarkingDefinitionStixIds.generate(type, definition),
            tenantId,
            null);
    return saveCreated(
            List.of(toEntity(tenantId, type, definition, input.color(), input.order(), freeStixId)))
        .getFirst();
  }

  // -- EXPORT --

  /**
   * Lists the marking definitions of one tenant matching the filter and the text search of the
   * input, without paging: what {@link #search} lists for the same input, sorted by type then
   * order.
   */
  @Transactional(readOnly = true)
  public List<MarkingDefinition> exportAll(
      @NotBlank String tenantId, @NotNull SearchPaginationInput input) {
    Specification<MarkingDefinition> filter = computeFilterGroupJpa(input.getFilterGroup());
    Specification<MarkingDefinition> search = computeSearchJpa(input.getTextSearch());
    return repository.findAll(
        restrictedToTenants(Set.of(tenantId), filter.and(search)), Sort.by("type", "order"));
  }

  // -- IMPORT --

  public void assertFeatureEnabled() {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.MARKING)) {
      throw new ElementNotFoundException("Marking definitions are not available");
    }
  }

  public void validateUploadedFile(@NotNull MultipartFile file) {
    UploadedFileUtils.validate(file, IMPORT_FILE_EXTENSIONS, MAX_IMPORT_FILE_SIZE, "1 Mb");
  }

  public RowImportResult importCsv(
      @NotBlank String tenantId, @NotBlank String userId, @NotNull MultipartFile file) {
    List<MarkingRow> rows;
    try (InputStream content = file.getInputStream()) {
      rows = MarkingCsvParser.parse(content);
    } catch (IOException e) {
      throw new BadRequestException("The file could not be read");
    }
    return importAll(tenantId, userId, rows);
  }

  /**
   * Creates the valid rows of an imported file and reports what became of every row. A bad row
   * never throws, so it cannot roll the batch back: it is skipped and listed in the result. Nothing
   * is ever overwritten.
   *
   * <p>The clearance of the caller is the one of {@link #create}, read once before the batch: a
   * marking created by the file never widens it.
   *
   * <p>Two imports of the same key at the same time can both pass the in-memory check; the second
   * then fails on the unique index and its whole batch rolls back, leaving nothing half-written.
   *
   * @param userId the caller, whose clearance bounds the order of the rows
   */
  public RowImportResult importAll(
      @NotBlank String tenantId, @NotBlank String userId, @NotNull List<MarkingRow> rows) {
    MarkingImportBatch.Outcome outcome = runBatch(tenantId, userId, rows);
    saveCreated(outcome.created());
    return outcome.result();
  }

  /**
   * What {@link #importAll} would report for these rows, without creating anything. Takes the same
   * order locks: a caller that imports after previewing in one transaction (the asset CSV import)
   * reads the orders once, after any concurrent write of the file's types.
   */
  @Transactional(readOnly = true)
  public RowImportResult previewAll(
      @NotBlank String tenantId, @NotBlank String userId, @NotNull List<MarkingRow> rows) {
    return runBatch(tenantId, userId, rows).result();
  }

  // Locked before the tenant's markings are read, so a concurrent write is seen or waits.
  private MarkingImportBatch.Outcome runBatch(
      String tenantId, String userId, List<MarkingRow> rows) {
    lockOrdersOf(tenantId, rows.stream().map(MarkingRow::type).filter(Objects::nonNull).toList());
    List<MarkingDefinition> existing = repository.findAllByTenantId(tenantId);
    return new MarkingImportBatch(tenantId, existing, clearanceOf(tenantId, userId), validator)
        .importRows(rows);
  }

  @Transactional(readOnly = true)
  public List<MarkingDefinition> findAllInTenant(@NotBlank String tenantId) {
    return repository.findAllByTenantId(tenantId);
  }

  /**
   * The markings the caller may place on a row of the tenant, including the ones a creation would
   * add: a definition of a type the tenant does not have yet is covered only when the caller is in
   * a group that receives every new marking, since nothing else would clear them for it.
   */
  @Transactional(readOnly = true)
  public AssignableMarkings assignableMarkings(@NotBlank String tenantId, @NotBlank String userId) {
    Set<String> existingTypes =
        repository.findAllByTenantId(tenantId).stream()
            .map(marking -> normalize(marking.getType()))
            .collect(Collectors.toSet());
    return new AssignableMarkings(
        clearanceOf(tenantId, userId),
        existingTypes,
        tenantGroupService.receivesNewMarkings(tenantId, userId));
  }

  // The one way a marking is created, by hand or by an import: saved, granted to the groups that
  // take every new marking, every cached clearance evicted, and counted once the transaction ends.
  private List<MarkingDefinition> saveCreated(List<MarkingDefinition> created) {
    if (created.isEmpty()) {
      return List.of();
    }
    List<MarkingDefinition> saved = new ArrayList<>();
    repository.saveAll(created).forEach(saved::add);
    tenantGroupService.grantToAutoNewMarkingGroups(saved);
    markingClearanceCacheManager.evictAll();
    runAfterCommit(() -> actionMetricCollector.addMarkingDefinitionCreatedCount(saved.size()));
    return saved;
  }

  // -- UPDATE --

  /**
   * Updates mutable fields of a marking definition while preserving immutable type and protection.
   *
   * <p>A definition above the caller's clearance is not found, and a new order may not take it
   * above that clearance either: lowering an uncleared definition into the caller's range would
   * grant them every row it marks, and raising one of theirs above it would lock them out of it.
   *
   * @param ctx transaction context containing tenant scope
   * @param markingDefinitionId identifier of the marking definition
   * @param input update payload
   * @param userId the current user, whose clearance bounds the definitions they may change
   * @return updated marking definition
   */
  public MarkingDefinition update(
      @NotNull TxCtx ctx,
      @NotBlank String markingDefinitionId,
      @NotNull MarkingDefinitionInput input,
      @NotBlank String userId) {
    MarkingDefinition existing = findByIdOrThrow(ctx, markingDefinitionId);
    String tenantId = existing.getTenant().getId();
    // Every update writes the order back: locked and re-read first, so a recolor loaded before a
    // concurrent order change neither restores the old order nor checks clearance on it.
    lockOrdersOf(tenantId, List.of(existing.getType()));
    entityManager.refresh(existing);
    assertClearedOrThrow(existing, markingClearanceCacheManager.findClearance(userId, tenantId));
    if (Boolean.TRUE.equals(existing.getProtectedDefinition())) {
      throw new BadRequestException("Protected marking definitions cannot be updated");
    }
    String type = normalize(input.type());
    String definition = normalize(input.definition());
    if (!Objects.equals(existing.getType(), type)) {
      throw new BadRequestException("Marking definition type is immutable");
    }
    boolean orderChanged = !Objects.equals(existing.getOrder(), input.order());
    // Before the duplicate check: a duplicate-name 400 on a forbidden order would reveal that a
    // definition above the caller's clearance carries that name.
    if (orderChanged) {
      assertWithinOwnClearance(tenantId, type, input.order(), userId);
    }
    validateUniqueOrThrow(type, definition, tenantId, existing.getId());
    // Only when the order changes: two definitions that shared an order before #10541 stay
    // editable.
    if (orderChanged) {
      validateUniqueOrderOrThrow(type, input.order(), tenantId, existing.getId());
    }
    // A derived STIX id follows a rename; one kept from an import is never rewritten.
    if (!Objects.equals(existing.getDefinition(), definition)
        && (existing.getStixId() == null
            || existing
                .getStixId()
                .equals(
                    MarkingDefinitionStixIds.generate(
                        existing.getType(), existing.getDefinition())))) {
      existing.setStixId(
          freeStixIdOrNull(
              MarkingDefinitionStixIds.generate(type, definition), tenantId, existing.getId()));
    }
    existing.setDefinition(definition);
    existing.setColor(input.color());
    existing.setOrder(input.order());
    MarkingDefinition saved = repository.save(existing);
    if (orderChanged) {
      // MarkingScopeResolver expands ordinality from `order`, per type: a clearance cached before
      // this change may now resolve to a different id set for every user holding a grant on this
      // type, not just this definition's own id - narrow eviction cannot express that, so this is
      // the one case that always pays for evictAll().
      markingClearanceCacheManager.evictAll();
    }
    runAfterCommit(actionMetricCollector::addMarkingDefinitionUpdatedCount);
    return saved;
  }

  // -- DELETE --

  /**
   * Deletes a marking definition when it is not protected.
   *
   * <p>Option 2 has no FK on {@code marking_ids} (tech-design-option-c.md §3.2), so nothing
   * cascades into the arrays: {@code groups_markings} grants are revoked through the groups (see
   * {@link TenantGroupService#revokeFromEveryGroup}), but the deleted id would otherwise survive
   * inside every row's array forever, hiding those rows from the entire platform with no error and
   * no way back through the API. The PO decision is that a definition must stay hard-deletable even
   * while still assigned, so the scrub below - not archiving - is the chosen mitigation.
   *
   * <p>A definition above the caller's clearance is not found: the scrub would declassify every row
   * it marks, and a caller cannot declassify what they cannot see.
   *
   * @param ctx transaction context containing tenant scope
   * @param markingDefinitionId identifier of the marking definition
   * @param userId the current user, whose clearance bounds the definitions they may delete
   */
  public void delete(
      @NotNull TxCtx ctx, @NotBlank String markingDefinitionId, @NotBlank String userId) {
    MarkingDefinition existing = findByIdOrThrow(ctx, markingDefinitionId);
    assertClearedOrThrow(
        existing, markingClearanceCacheManager.findClearance(userId, existing.getTenant().getId()));
    if (Boolean.TRUE.equals(existing.getProtectedDefinition())) {
      throw new BadRequestException("Protected marking definitions cannot be deleted");
    }
    tenantGroupService.revokeFromEveryGroup(existing);
    repository.delete(existing);
    scrubMarkingIds(markingDefinitionId);
    // A clearance derived from the revoked groups_markings grants before the delete is still
    // cached and would otherwise keep granting access to this id.
    markingClearanceCacheManager.evictAll();
  }

  /**
   * Removes {@code markingDefinitionId} from the {@code marking_ids} array of every table the
   * schema marks — not just the currently active ones.
   *
   * <p>Schema-driven off {@link AllTablesWithMarkingIds}, deliberately <b>not</b> the
   * allowlist-narrowed {@link io.openaev.config.MarkedTables} the statement inspector filters
   * against: a marking write is not feature-gated, so a table can carry {@code marking_ids} values
   * while inactive, and this id must not survive as a dangling entry that resurfaces the moment the
   * table is later activated.
   *
   * <p>The {@code @>} containment guard (tech-design-option-c.md §3.2, mitigation 2) lets the GIN
   * index select candidate rows; without it every row of every marked table would be rewritten
   * regardless of whether it holds the id.
   */
  private void scrubMarkingIds(String markingDefinitionId) {
    for (String table : allTablesWithMarkingIds.tableNames()) {
      jdbcTemplate.update(
          "UPDATE "
              + table
              + " SET marking_ids = array_remove(marking_ids, ?) WHERE COALESCE(marking_ids, '{}'::text[]) @> ARRAY[?]::text[]",
          markingDefinitionId,
          markingDefinitionId);
    }
  }

  /**
   * Defers {@code action} until the surrounding transaction commits, matching {@link
   * io.openaev.service.tenants.TenantService}'s pattern for post-commit side effects: {@code
   * repository.save} may not flush until commit, so running the metric increment eagerly would
   * record a creation/update even if a later step (mapping, constraint, or commit failure) rolls
   * the transaction back. Falls back to running immediately when no transaction is active (e.g.
   * direct unit invocation outside a Spring transaction).
   */
  private void runAfterCommit(Runnable action) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              action.run();
            }
          });
    } else {
      action.run();
    }
  }

  /**
   * The STIX id when no other definition of the tenant carries it, else {@code null}: two local
   * definitions OpenCTI names alike (TLP:WHITE next to TLP:CLEAR) keep working, the second one
   * without a shared name.
   */
  private String freeStixIdOrNull(String stixId, String tenantId, String ignoredId) {
    boolean carriedByAnother =
        repository
            .findByStixIdAndTenantId(stixId, tenantId)
            .filter(other -> !other.getId().equals(ignoredId))
            .isPresent();
    return carriedByAnother ? null : stixId;
  }

  private void validateUniqueOrThrow(
      String type, String definition, String tenantId, String ignoredId) {
    boolean duplicateExists =
        repository.existsByTypeAndDefinitionAndTenantIdExcludingId(
            type, definition, tenantId, ignoredId);
    if (duplicateExists) {
      throw new BadRequestException(
          "A marking definition with the same type and definition already exists");
    }
  }

  /**
   * Whether an import at this order of the type should be reported a conflict, as {@link #create}
   * would refuse it. False above the caller's clearance, where create refuses it without telling
   * whether a hidden definition holds the order.
   */
  public boolean isOrderTakenWithinClearance(
      String type, int order, String tenantId, String userId) {
    lockOrdersOf(tenantId, List.of(type));
    if (typeExists(tenantId, type) && !clearanceOf(tenantId, userId).allows(type, order)) {
      return false;
    }
    return isOrderTaken(type, order, tenantId, null);
  }

  // Two definitions of one type at one order would be the same clearance level under two names.
  // The caller holds the order lock of the type, so its write cannot race another one.
  private boolean isOrderTaken(String type, int order, String tenantId, String ignoredId) {
    return repository.existsByTypeAndOrderAndTenantIdExcludingId(type, order, tenantId, ignoredId);
  }

  /**
   * Takes the {@link #orderLockKey order lock} of each type in the tenant, once and in ascending
   * key order so two writers sharing types cannot deadlock. Held until the caller's transaction
   * ends: the caller checks and writes the orders in that same transaction.
   */
  public void lockOrdersOf(@NotBlank String tenantId, @NotNull Collection<String> types) {
    types.stream()
        .map(type -> orderLockKey(tenantId, type))
        .distinct()
        .sorted()
        .forEach(repository::lockTypeOrders);
  }

  /**
   * Key of the transaction-scoped advisory lock serialising the orders of a type in a tenant: the
   * fixed {@link #ORDER_LOCK_NAMESPACE} in the high 32 bits and the hash of the tenant and the
   * normalized type in the low 32 bits. A hash collision only serialises two unrelated writes.
   */
  public static long orderLockKey(String tenantId, String type) {
    String scope = tenantId + ":" + normalize(type);
    return (ORDER_LOCK_NAMESPACE << 32) | (scope.hashCode() & 0xFFFF_FFFFL);
  }

  private void validateUniqueOrderOrThrow(
      String type, int order, String tenantId, String ignoredId) {
    if (isOrderTaken(type, order, tenantId, ignoredId)) {
      throw new BadRequestException(DUPLICATE_ORDER_MESSAGE);
    }
  }

  private Optional<Specification<MarkingDefinition>> assignableSpecification(TxCtx ctx) {
    return tenantAndClearanceSpecification(
        TxCtxScopeUtils.tenantIdsFromHTTPCtx(ctx), markingScopeSupplier.clearanceFor(ctx));
  }

  // The one restriction every list of marking definitions goes through, so what narrows `search`
  // narrows the export with it.
  private static Specification<MarkingDefinition> restrictedToTenants(
      Set<String> tenantIds, Specification<MarkingDefinition> specification) {
    return tenantSpecification(tenantIds).and(specification);
  }

  private Page<MarkingDefinition> findAllByTenantIds(
      Set<String> tenantIds,
      Specification<MarkingDefinition> specification,
      org.springframework.data.domain.Pageable pageable) {
    if (tenantIds.isEmpty()) {
      return Page.empty(pageable);
    }
    return repository.findAll(restrictedToTenants(tenantIds, specification), pageable);
  }
}
