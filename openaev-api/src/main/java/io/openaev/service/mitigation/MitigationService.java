package io.openaev.service.mitigation;

import static io.openaev.api.mitigation.MitigationMapper.copyContent;
import static io.openaev.database.model.guidance.GuidanceAuthor.HUMAN;
import static io.openaev.database.repository.MitigationRepository.isCollectorMitigation;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;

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
import io.openaev.database.repository.MitigationRepository;
import io.openaev.rest.attack_pattern.service.AttackPatternService;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.service.AssetService;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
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
    return mitigations;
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
    return mitigations;
  }

  /** The vendors a mitigation can be written for: the security platforms of deployed collectors. */
  @Transactional(readOnly = true)
  public List<SecurityPlatform> vendors(String tenantId) {
    return collectorService.securityPlatformCollectors(tenantId).stream()
        .map(Collector::getSecurityPlatform)
        .filter(Objects::nonNull)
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
    return buildPaginationJPA(
            (specification, pageable) ->
                mitigationRepository.findAll(specification.and(isCollectorMitigation()), pageable),
            input,
            Mitigation.class)
        .map(CollectorMitigation.class::cast);
  }

  // -- CREATE --

  public ActionMitigation createForAction(String tenantId, String actionId, MitigationInput input) {
    checkAction(input);
    InjectorContract action = injectorContractService.injectorContractInTenant(actionId, tenantId);
    ActionMitigation mitigation = new ActionMitigation();
    mitigation.setTenant(action.getTenant());
    mitigation.setInjectorContract(action);
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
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
    writeCollectorContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
  }

  /**
   * Creates or replaces each mitigation by its external id, in the given tenant: a collector
   * imports the same catalog again and again.
   */
  public List<CollectorMitigation> upsertForCollector(
      String tenantId, List<MitigationInput> inputs) {
    inputs.forEach(MitigationService::checkCollector);
    List<CollectorMitigation> upserted = new ArrayList<>();
    for (MitigationInput input : inputs) {
      CollectorMitigation mitigation =
          mitigationRepository
              .findCollectorMitigationByExternalId(tenantId, input.externalId())
              .orElseGet(
                  () -> {
                    CollectorMitigation created = new CollectorMitigation();
                    created.setTenant(new Tenant(tenantId));
                    return created;
                  });
      writeCollectorContent(mitigation, input, tenantId);
      upserted.add(mitigation);
    }
    mitigationRepository.saveAll(upserted);
    return upserted;
  }

  // -- UPDATE --

  public ActionMitigation updateForAction(
      String tenantId, String actionId, String mitigationId, MitigationInput input) {
    checkAction(input);
    ActionMitigation mitigation = actionMitigation(tenantId, actionId, mitigationId);
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
  }

  public InjectMitigation updateForInject(
      TxCtx ctx, String tenantId, String injectId, String mitigationId, MitigationInput input) {
    checkInject(input);
    injectService.existsInScope(ctx, injectId);
    InjectMitigation mitigation = injectMitigation(tenantId, injectId, mitigationId);
    mitigation.setAsset(asset(input.assetId(), tenantId));
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
  }

  public CollectorMitigation updateForCollector(String mitigationId, MitigationInput input) {
    checkCollector(input);
    CollectorMitigation mitigation = findCollectorMitigation(mitigationId);
    writeCollectorContent(mitigation, input, mitigation.getTenant().getId());
    mitigation.setUpdatedAt(Instant.now());
    return mitigationRepository.save(mitigation);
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
    mitigation.setUpdatedAt(Instant.now());
  }

  // Attack patterns are resolved in the tenant of the mitigation: an id of another tenant is an
  // unknown id. An unknown id is refused rather than dropped: the mitigation would be saved without
  // that technique and never shown on the actions that use it.
  private void writeCollectorContent(
      CollectorMitigation mitigation, MitigationInput input, String tenantId) {
    Set<String> ids = new HashSet<>(input.attackPatternsIds());
    List<AttackPattern> attackPatterns =
        attackPatternService.getAttackPatternsByInternalIds(ids, tenantId);
    if (attackPatterns.size() != ids.size()) {
      attackPatterns.forEach(attackPattern -> ids.remove(attackPattern.getId()));
      throw new ElementNotFoundException("Attack patterns not found: " + ids);
    }
    copyContent(input, mitigation);
    mitigation.setAttackPatterns(attackPatterns);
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
    return mitigationRepository
        .findActionMitigation(tenantId, action.getId(), mitigationId)
        .orElseThrow(() -> new ElementNotFoundException("Mitigation not found"));
  }

  private InjectMitigation injectMitigation(String tenantId, String injectId, String mitigationId) {
    return mitigationRepository
        .findInjectMitigation(tenantId, injectId, mitigationId)
        .orElseThrow(() -> new ElementNotFoundException("Mitigation not found"));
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
