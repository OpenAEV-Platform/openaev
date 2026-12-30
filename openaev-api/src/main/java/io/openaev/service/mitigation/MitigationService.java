package io.openaev.service.mitigation;

import static io.openaev.api.mitigation.MitigationMapper.copyContent;
import static io.openaev.database.model.guidance.GuidanceAuthor.HUMAN;
import static io.openaev.utils.pagination.PaginationUtils.buildPageable;
import static io.openaev.utils.pagination.SearchUtilsJpa.computeSearchJpa;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toCollection;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.ActionMitigation;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.Collector;
import io.openaev.database.model.CollectorMitigation;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectMitigation;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Mitigation;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.CollectorMitigationRepository;
import io.openaev.database.repository.MitigationRepository;
import io.openaev.rest.attack_pattern.service.AttackPatternService;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.service.AssetService;
import io.openaev.utils.FilterUtilsJpa;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mitigations written by a person on an action or an inject, the list a user reads for them, and
 * the mitigations collectors import.
 */
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class MitigationService {

  private final MitigationRepository mitigationRepository;
  private final CollectorMitigationRepository collectorMitigationRepository;
  private final InjectorContractService injectorContractService;
  private final InjectService injectService;
  private final AssetService assetService;
  private final CollectorService collectorService;
  private final AttackPatternService attackPatternService;

  // -- LIST --

  /**
   * The mitigations of an action: its own templates first, then the collector mitigations of the
   * attack patterns it uses.
   */
  @Transactional(readOnly = true)
  public List<Mitigation> forAction(String tenantId, String actionId) {
    InjectorContract action = injectorContractService.injectorContractInTenant(actionId, tenantId);
    List<Mitigation> mitigations = new ArrayList<>();
    addActionAndCollectorMitigations(mitigations, tenantId, action);
    return withVisibleVendor(mitigations);
  }

  /**
   * The mitigations of an inject: the ones written for it first, then its action's templates, then
   * the collector mitigations of the attack patterns its action uses.
   */
  @Transactional(readOnly = true)
  public List<Mitigation> forInject(TxCtx ctx, String tenantId, String injectId) {
    Inject inject = injectService.inject(ctx, injectId);
    List<Mitigation> mitigations =
        new ArrayList<>(mitigationRepository.findInjectMitigations(tenantId, injectId));
    inject
        .getInjectorContract()
        .ifPresent(action -> addActionAndCollectorMitigations(mitigations, tenantId, action));
    return withVisibleVendor(mitigations);
  }

  /** The vendors a mitigation can be written for: the security platforms of deployed collectors. */
  @Transactional(readOnly = true)
  public List<SecurityPlatform> vendors(String tenantId) {
    List<SecurityPlatform> platforms =
        collectorService.securityPlatformCollectors(tenantId).stream()
            .map(Collector::getSecurityPlatform)
            .filter(Objects::nonNull)
            .toList();
    // A collector is not hidden by the markings of its platform: keep only the platforms the
    // reader is cleared for, before anything reads them.
    Set<String> visible =
        assetService.visibleAssetIds(platforms.stream().map(SecurityPlatform::getId).toList());
    return platforms.stream()
        .filter(platform -> visible.contains(platform.getId()))
        .distinct()
        .toList();
  }

  @Transactional(readOnly = true)
  public List<CollectorMitigation> collectorMitigations() {
    return mitigationRepository.findCollectorMitigations();
  }

  @Transactional(readOnly = true)
  public CollectorMitigation collectorMitigation(String mitigationId) {
    return findCollectorMitigation(mitigationId);
  }

  @Transactional(readOnly = true)
  public List<AttackPattern> collectorMitigationAttackPatterns(String mitigationId) {
    return new ArrayList<>(findCollectorMitigation(mitigationId).getAttackPatterns());
  }

  // -- SEARCH --

  @Transactional(readOnly = true)
  public Page<CollectorMitigation> searchCollectorMitigations(SearchPaginationInput input) {
    Specification<CollectorMitigation> specification =
        FilterUtilsJpa.<CollectorMitigation>computeFilterGroupJpa(input.getFilterGroup())
            .and(computeSearchJpa(input.getTextSearch()));
    return collectorMitigationRepository.findAll(
        specification, buildPageable(input, CollectorMitigation.class));
  }

  // -- CREATE --

  public ActionMitigation createForAction(String tenantId, String actionId, MitigationInput input) {
    checkAction(input);
    InjectorContract action = injectorContractService.injectorContractInTenant(actionId, tenantId);
    ActionMitigation mitigation = new ActionMitigation();
    mitigation.setTenant(action.getTenant());
    mitigation.setInjectorContract(action);
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.saveAndFlush(mitigation);
  }

  public InjectMitigation createForInject(
      TxCtx ctx, String tenantId, String injectId, MitigationInput input) {
    checkInject(input);
    Inject inject = injectService.inject(ctx, injectId);
    InjectMitigation mitigation = new InjectMitigation();
    mitigation.setTenant(inject.getTenant());
    mitigation.setInject(inject);
    mitigation.setAsset(asset(input.assetId(), tenantId));
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
  }

  public CollectorMitigation createForCollector(String tenantId, MitigationInput input) {
    checkCollector(input);
    CollectorMitigation mitigation = new CollectorMitigation();
    mitigation.setTenant(new Tenant(tenantId));
    writeCollectorContent(mitigation, input, attackPatterns(List.of(input), tenantId));
    return mitigationRepository.save(mitigation);
  }

  /**
   * Creates or replaces each mitigation by its external id, in the given tenant: a collector
   * imports the same catalog again and again. One external id sent twice keeps the last one. An
   * unknown attack pattern refuses the whole batch.
   */
  public List<CollectorMitigation> upsertForCollector(
      String tenantId, List<MitigationInput> inputs) {
    inputs.forEach(MitigationService::checkCollector);
    Map<String, MitigationInput> lastByExternalId = new LinkedHashMap<>();
    inputs.forEach(input -> lastByExternalId.put(input.externalId(), input));
    Map<String, AttackPattern> attackPatterns = attackPatterns(lastByExternalId.values(), tenantId);
    Map<String, CollectorMitigation> existing =
        mitigationRepository
            .findCollectorMitigationsByExternalIds(tenantId, lastByExternalId.keySet())
            .stream()
            .collect(toMap(CollectorMitigation::getExternalId, identity()));
    List<CollectorMitigation> upserted = new ArrayList<>();
    lastByExternalId.forEach(
        (externalId, input) -> {
          CollectorMitigation mitigation = existing.get(externalId);
          if (mitigation == null) {
            mitigation = new CollectorMitigation();
            mitigation.setTenant(new Tenant(tenantId));
          }
          writeCollectorContent(mitigation, input, attackPatterns);
          upserted.add(mitigation);
        });
    mitigationRepository.saveAllAndFlush(upserted);
    return upserted;
  }

  // -- UPDATE --

  public ActionMitigation updateForAction(
      String tenantId, String actionId, String mitigationId, MitigationInput input) {
    checkAction(input);
    ActionMitigation mitigation = actionMitigation(tenantId, actionId, mitigationId);
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.saveAndFlush(mitigation);
  }

  public InjectMitigation updateForInject(
      TxCtx ctx, String tenantId, String injectId, String mitigationId, MitigationInput input) {
    checkInject(input);
    injectService.existsInScope(ctx, injectId);
    InjectMitigation mitigation = injectMitigation(tenantId, injectId, mitigationId);
    mitigation.setAsset(asset(input.assetId(), tenantId));
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.saveAndFlush(mitigation);
  }

  public CollectorMitigation updateForCollector(String mitigationId, MitigationInput input) {
    checkCollector(input);
    CollectorMitigation mitigation = findCollectorMitigation(mitigationId);
    writeCollectorContent(
        mitigation, input, attackPatterns(List.of(input), mitigation.getTenant().getId()));
    return mitigationRepository.saveAndFlush(mitigation);
  }

  // -- DELETE --

  public void deleteForAction(String tenantId, String actionId, String mitigationId) {
    mitigationRepository.delete(actionMitigation(tenantId, actionId, mitigationId));
  }

  public void deleteForInject(TxCtx ctx, String tenantId, String injectId, String mitigationId) {
    injectService.existsInScope(ctx, injectId);
    mitigationRepository.delete(injectMitigation(tenantId, injectId, mitigationId));
  }

  // Loads the row first, so an id of an action or inject mitigation is not found here.
  public void deleteForCollector(String mitigationId) {
    mitigationRepository.delete(findCollectorMitigation(mitigationId));
  }

  // Loads mitigations for an action or a collector, filtering them based on the attacks patterns,
  // in order to display them within the actions or the injects.
  private void addActionAndCollectorMitigations(
      List<Mitigation> mitigations, String tenantId, InjectorContract action) {
    mitigations.addAll(mitigationRepository.findActionMitigations(tenantId, action.getId()));
    List<String> attackPatternIds =
        action.getAttackPatterns().stream().map(AttackPattern::getId).toList();
    if (!attackPatternIds.isEmpty()) {
      mitigations.addAll(
          mitigationRepository.findCollectorMitigationsByAttackPatterns(
              tenantId, attackPatternIds));
    }
  }

  // A person wrote or changed the text: it is theirs now, and fits the action as it is.
  private void writeContent(Mitigation mitigation, MitigationInput input, String tenantId) {
    copyContent(input, mitigation);
    mitigation.setSecurityPlatform(securityPlatform(input.securityPlatformId(), tenantId));
    mitigation.setAuthor(HUMAN);
    mitigation.setOutdated(false);
  }

  // Attack patterns are resolved in the tenant of the mitigation, once for all the inputs: an id of
  // another tenant is an unknown id. An unknown id is refused rather than dropped: the mitigation
  // would be saved without that technique and never shown on the actions that use it.
  private Map<String, AttackPattern> attackPatterns(
      Collection<MitigationInput> inputs, String tenantId) {
    Set<String> ids = new HashSet<>();
    inputs.forEach(input -> ids.addAll(input.attackPatternsIds()));
    Map<String, AttackPattern> found =
        attackPatternService.getAttackPatternsByInternalIds(ids, tenantId).stream()
            .collect(toMap(AttackPattern::getId, identity()));
    ids.removeAll(found.keySet());
    if (!ids.isEmpty()) {
      throw new ElementNotFoundException("Attack patterns not found: " + ids);
    }
    return found;
  }

  private void writeCollectorContent(
      CollectorMitigation mitigation,
      MitigationInput input,
      Map<String, AttackPattern> attackPatterns) {
    copyContent(input, mitigation);
    Set<String> wanted = Set.copyOf(input.attackPatternsIds());
    if (!wanted.equals(
        mitigation.getAttackPatterns().stream().map(AttackPattern::getId).collect(toSet()))) {
      mitigation.setAttackPatterns(
          wanted.stream().map(attackPatterns::get).collect(toCollection(ArrayList::new)));
      // The links are in another table: changing them alone does not move the update date.
      mitigation.setUpdatedAt(Instant.now());
    }
  }

  // A vendor the reader is not cleared for hides the whole mitigation: it is written for that
  // platform, and its id must not surface (ADR-016).
  private List<Mitigation> withVisibleVendor(List<Mitigation> mitigations) {
    Set<String> visible = assetService.visibleAssetIds(vendorIds(mitigations));
    return mitigations.stream()
        .filter(mitigation -> hasVisibleVendor(mitigation, visible))
        .toList();
  }

  private void requireVisibleVendor(Mitigation mitigation) {
    if (!hasVisibleVendor(
        mitigation, assetService.visibleAssetIds(vendorIds(List.of(mitigation))))) {
      throw new ElementNotFoundException("Mitigation not found");
    }
  }

  private static List<String> vendorIds(List<? extends Mitigation> mitigations) {
    return mitigations.stream()
        .map(Mitigation::getSecurityPlatform)
        .filter(Objects::nonNull)
        .map(SecurityPlatform::getId)
        .toList();
  }

  private static boolean hasVisibleVendor(Mitigation mitigation, Set<String> visible) {
    return mitigation.getSecurityPlatform() == null
        || visible.contains(mitigation.getSecurityPlatform().getId());
  }

  // Not transactional, so the methods of this class can call it: a call to a @Transactional
  // method of the same class would skip the Spring proxy.
  private CollectorMitigation findCollectorMitigation(String mitigationId) {
    return mitigationRepository
        .findCollectorMitigation(mitigationId)
        .orElseThrow(() -> new ElementNotFoundException("Mitigation not found"));
  }

  // The path may name the action by its external id: the contract lookup accepts both.
  private ActionMitigation actionMitigation(String tenantId, String actionId, String mitigationId) {
    InjectorContract action = injectorContractService.injectorContractInTenant(actionId, tenantId);
    ActionMitigation mitigation =
        mitigationRepository
            .findActionMitigation(tenantId, action.getId(), mitigationId)
            .orElseThrow(() -> new ElementNotFoundException("Mitigation not found"));
    requireVisibleVendor(mitigation);
    return mitigation;
  }

  private InjectMitigation injectMitigation(String tenantId, String injectId, String mitigationId) {
    InjectMitigation mitigation =
        mitigationRepository
            .findInjectMitigation(tenantId, injectId, mitigationId)
            .orElseThrow(() -> new ElementNotFoundException("Mitigation not found"));
    requireVisibleVendor(mitigation);
    return mitigation;
  }

  // Resolved in the tenant of the mitigation, under the reader's marking: an asset of another
  // tenant, or one the user is not cleared for, is an unknown id.
  private Asset asset(String assetId, String tenantId) {
    if (assetId == null) {
      return null;
    }
    return assetService.assets(List.of(assetId), tenantId).stream()
        .findFirst()
        .orElseThrow(() -> new ElementNotFoundException("Asset not found: " + assetId));
  }

  private SecurityPlatform securityPlatform(String securityPlatformId, String tenantId) {
    if (securityPlatformId == null) {
      return null;
    }
    return assetService.assets(List.of(securityPlatformId), tenantId).stream()
        .filter(SecurityPlatform.class::isInstance)
        .map(SecurityPlatform.class::cast)
        .findFirst()
        .orElseThrow(
            () ->
                new ElementNotFoundException("Security platform not found: " + securityPlatformId));
  }

  // Every kind of mitigation shares one input, so each kind checks it takes only its own fields. A
  // field of another kind is refused rather than dropped: a person must not set the external id a
  // collector matches on, or a later import could overwrite their text.

  // An action template applies to every host, so it names none.
  private static void checkAction(MitigationInput input) {
    refuse(input.assetId() != null, "mitigation_asset_id");
    refuseCollectorFields(input);
    requireControlType(input);
  }

  private static void checkInject(MitigationInput input) {
    refuseCollectorFields(input);
    requireControlType(input);
  }

  // A collector mitigation is matched on its external id and is about no host and no vendor.
  private static void checkCollector(MitigationInput input) {
    refuse(input.assetId() != null, "mitigation_asset_id");
    refuse(input.securityPlatformId() != null, "mitigation_security_platform");
    if (input.externalId() == null || input.externalId().isBlank()) {
      throw new BadRequestException(
          "mitigation_external_id is required for a collector mitigation");
    }
    // The update replaces the links, so a missing list would silently remove them all.
    if (input.attackPatternsIds() == null) {
      throw new BadRequestException(
          "mitigation_attack_patterns is required for a collector mitigation");
    }
  }

  private static void refuseCollectorFields(MitigationInput input) {
    refuse(input.externalId() != null, "mitigation_external_id");
    refuse(input.source() != null, "mitigation_source");
    // The details say where a mitigation comes from: a person cannot claim an origin.
    refuse(input.details() != null, "mitigation_details");
    refuse(
        input.attackPatternsIds() != null && !input.attackPatternsIds().isEmpty(),
        "mitigation_attack_patterns");
  }

  private static void requireControlType(MitigationInput input) {
    if (input.controlType() == null) {
      throw new BadRequestException("mitigation_control_type is required");
    }
  }

  private static void refuse(boolean present, String field) {
    if (present) {
      throw new BadRequestException(field + " is not allowed for this kind of mitigation");
    }
  }
}
