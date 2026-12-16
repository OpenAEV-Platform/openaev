package io.openaev.rest.mitigation;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;

import io.openaev.aop.AccessControl;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.database.repository.CollectorMitigationRepository;
import io.openaev.database.specification.AttackPatternSpecification;
import io.openaev.rest.attack_pattern.AttackPatternInitializer;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.rest.mitigation.form.MitigationCreateInput;
import io.openaev.rest.mitigation.form.MitigationUpdateInput;
import io.openaev.rest.mitigation.form.MitigationUpsertInput;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/**
 * The mitigations collectors import, which belong to the attack pattern taxonomy: their writes
 * require the capabilities of {@link ResourceType#ATTACK_PATTERN}. Every read and write is typed on
 * {@link CollectorMitigation}, so this API never sees nor changes an action or inject mitigation,
 * whose rights and Enterprise Edition check live in {@code io.openaev.api.mitigation}.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping({MitigationApi.MITIGATION_URI, MitigationApi.TENANT_MITIGATION_URI})
public class MitigationApi extends RestBehavior {

  public static final String MITIGATION_URI = "/api/mitigations";
  public static final String TENANT_MITIGATION_URI = TENANT_PREFIX + "/mitigations";

  private final CollectorMitigationRepository collectorMitigationRepository;
  private final AttackPatternRepository attackPatternRepository;
  private final TenantWriteScopeResolver writeScopeResolver;

  // -- READ --

  @GetMapping
  @Transactional
  @AccessControl(
      skipRBAC =
          true) // TODO: Mitigation API is not called anywhere yet (by us or opencti), so no RBAC
  // yet
  // TxCtx is resolved from the request and applied by the transaction aspect; it scopes this read
  // to the caller's tenants. The handler does not use it directly.
  public Iterable<CollectorMitigation> mitigations(TxCtx ctx) {
    return hydrated(fromIterable(collectorMitigationRepository.findAll()));
  }

  @PostMapping("/search")
  @Transactional
  @AccessControl(
      skipRBAC =
          true) // TODO: Mitigation API is not called anywhere yet (by us or opencti), so no RBAC
  // yet
  // TxCtx scopes the search to the caller's tenants. The handler does not use it directly.
  public Page<CollectorMitigation> mitigations(
      TxCtx ctx, @RequestBody @Valid final SearchPaginationInput searchPaginationInput) {
    Page<CollectorMitigation> page =
        buildPaginationJPA(
            (Specification<CollectorMitigation> specification, Pageable pageable) ->
                this.collectorMitigationRepository.findAll(specification, pageable),
            searchPaginationInput,
            CollectorMitigation.class);
    // Same reason as the list and detail reads above: attackPatterns is lazy, so without this
    // Jackson loads it after the transaction has closed, outside the scope, and an in-scope link
    // serializes as an empty array.
    hydrated(page.getContent());
    return page;
  }

  @GetMapping("/{mitigationId}")
  @Transactional
  @AccessControl(
      skipRBAC =
          true) // TODO: Mitigation API is not called anywhere yet (by us or opencti), so no RBAC
  // yet
  // TxCtx scopes this read to the caller's tenants. The handler does not use it directly.
  public CollectorMitigation mitigation(TxCtx ctx, @PathVariable String mitigationId) {
    return hydrated(
        collectorMitigationRepository
            .findById(mitigationId)
            .orElseThrow(ElementNotFoundException::new));
  }

  @GetMapping("/{mitigationId}/attack_patterns")
  @Transactional
  @AccessControl(
      skipRBAC =
          true) // TODO: Mitigation API is not called anywhere yet (by us or opencti), so no RBAC
  // yet
  // TxCtx scopes the parent lookup to the caller's tenants. The handler does not use it directly.
  public Iterable<AttackPattern> injectorContracts(TxCtx ctx, @PathVariable String mitigationId) {
    collectorMitigationRepository.findById(mitigationId).orElseThrow(ElementNotFoundException::new);
    return attackPatternRepository.findAll(
        AttackPatternSpecification.fromAttackPattern(mitigationId));
  }

  // -- CREATE --

  @PostMapping
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.ATTACK_PATTERN)
  @Transactional(rollbackFor = Exception.class)
  public CollectorMitigation createMitigation(
      TxCtx ctx, @Valid @RequestBody MitigationCreateInput input) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    CollectorMitigation mitigation = new CollectorMitigation();
    mitigation.setUpdateAttributes(input);
    mitigation.setAttackPatterns(
        attackPatternRepository.findAllByIdInTenant(input.getAttackPatternsIds(), tenantId));
    mitigation.setTenant(new Tenant(tenantId));
    return hydrated(collectorMitigationRepository.save(mitigation));
  }

  // -- UPDATE --

  @PutMapping("/{mitigationId}")
  @Transactional
  @AccessControl(
      resourceId = "#mitigationId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.ATTACK_PATTERN)
  // TxCtx scopes the lookup and the update to the caller's tenants; a mitigation outside the scope
  // is not found, so a cross-tenant write cannot reach it. The handler does not use it directly.
  public CollectorMitigation updateMitigation(
      TxCtx ctx,
      @NotBlank @PathVariable final String mitigationId,
      @Valid @RequestBody MitigationUpdateInput input) {
    CollectorMitigation mitigation =
        this.collectorMitigationRepository
            .findById(mitigationId)
            .orElseThrow(ElementNotFoundException::new);
    mitigation.setUpdateAttributes(input);
    mitigation.setAttackPatterns(
        attackPatternRepository.findAllByIdInTenant(
            input.getAttackPatternsIds(), mitigation.getTenant().getId()));
    mitigation.setUpdatedAt(Instant.now());
    return hydrated(collectorMitigationRepository.save(mitigation));
  }

  // -- UPSERT --

  @PostMapping("/upsert")
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.ATTACK_PATTERN)
  @Transactional(rollbackFor = Exception.class)
  public Iterable<CollectorMitigation> upsertMitigation(
      TxCtx ctx, @Valid @RequestBody MitigationUpsertInput input) {
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    List<MitigationCreateInput> mitigations = input.getMitigations();
    return hydrated(new ArrayList<>(upsertMitigations(mitigations, tenantId)));
  }

  private List<CollectorMitigation> upsertMitigations(
      List<MitigationCreateInput> mitigations, String tenantId) {
    List<CollectorMitigation> upserted = new ArrayList<>();
    mitigations.forEach(
        mitigationInput -> {
          String mitigationExternalId = mitigationInput.getExternalId();
          Optional<CollectorMitigation> optionalMitigation =
              collectorMitigationRepository.findByExternalId(mitigationExternalId);
          List<AttackPattern> attackPatterns =
              !mitigationInput.getAttackPatternsIds().isEmpty()
                  ? attackPatternRepository.findAllByIdInTenant(
                      mitigationInput.getAttackPatternsIds(), tenantId)
                  : List.of();
          if (optionalMitigation.isEmpty()) {
            CollectorMitigation newMitigation = new CollectorMitigation();
            newMitigation.setStixId(mitigationInput.getStixId());
            newMitigation.setExternalId(mitigationExternalId);
            newMitigation.setAttackPatterns(attackPatterns);
            newMitigation.setName(mitigationInput.getName());
            newMitigation.setDescription(mitigationInput.getDescription());
            newMitigation.setLogSources(mitigationInput.getLogSources());
            newMitigation.setThreatHuntingTechniques(mitigationInput.getThreatHuntingTechniques());
            newMitigation.setTenant(new Tenant(tenantId));
            upserted.add(newMitigation);
          } else {
            CollectorMitigation mitigation = optionalMitigation.get();
            mitigation.setStixId(mitigationInput.getStixId());
            mitigation.setAttackPatterns(attackPatterns);
            mitigation.setName(mitigationInput.getName());
            mitigation.setDescription(mitigationInput.getDescription());
            mitigation.setLogSources(mitigationInput.getLogSources());
            mitigation.setThreatHuntingTechniques(mitigationInput.getThreatHuntingTechniques());
            upserted.add(mitigation);
          }
        });
    return fromIterable(this.collectorMitigationRepository.saveAll(upserted));
  }

  // -- DELETE --

  @DeleteMapping("/{mitigationId}")
  @Transactional
  @AccessControl(
      resourceId = "#mitigationId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.ATTACK_PATTERN)
  // TxCtx scopes the delete to the caller's tenants; a delete outside the scope matches no row and
  // removes nothing. The handler does not use it directly.
  public void deleteMitigation(TxCtx ctx, @PathVariable String mitigationId) {
    collectorMitigationRepository.deleteById(mitigationId);
  }

  /**
   * See {@link AttackPatternInitializer}: {@code mitigation_attack_patterns} is serialized after
   * the scoped transaction closed, so the association is hydrated while the scope is still set.
   */
  private List<CollectorMitigation> hydrated(List<CollectorMitigation> mitigations) {
    AttackPatternInitializer.initializeFromMitigations(mitigations);
    return mitigations;
  }

  private CollectorMitigation hydrated(CollectorMitigation mitigation) {
    return hydrated(List.of(mitigation)).getFirst();
  }
}
