package io.openaev.service.mitigation;

import static io.openaev.api.mitigation.MitigationMapper.copyContent;
import static io.openaev.database.model.guidance.GuidanceAuthor.HUMAN;

import io.openaev.api.mitigation.dto.MitigationInput;
import io.openaev.database.model.ActionMitigation;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.Collector;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectMitigation;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Mitigation;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.repository.MitigationRepository;
import io.openaev.rest.collector.service.CollectorService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.service.AssetService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mitigations written by a person on an action or an inject, and the list a user reads for them.
 * Collector mitigations are only read here: the collectors write them through their upsert.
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
  public List<Mitigation> forInject(String tenantId, String injectId) {
    Inject inject = injectService.injectInTenant(injectId, tenantId);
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

  // -- CREATE --

  public ActionMitigation createForAction(String tenantId, String actionId, MitigationInput input) {
    refuseAsset(input);
    InjectorContract action = injectorContractService.injectorContractInTenant(actionId, tenantId);
    ActionMitigation mitigation = new ActionMitigation();
    mitigation.setTenant(action.getTenant());
    mitigation.setInjectorContract(action);
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
  }

  public InjectMitigation createForInject(String tenantId, String injectId, MitigationInput input) {
    Inject inject = injectService.injectInTenant(injectId, tenantId);
    InjectMitigation mitigation = new InjectMitigation();
    mitigation.setTenant(inject.getTenant());
    mitigation.setInject(inject);
    mitigation.setAsset(asset(input.assetId(), tenantId));
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
  }

  // -- UPDATE --

  public ActionMitigation updateForAction(
      String tenantId, String actionId, String mitigationId, MitigationInput input) {
    refuseAsset(input);
    ActionMitigation mitigation = actionMitigation(tenantId, actionId, mitigationId);
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
  }

  public InjectMitigation updateForInject(
      String tenantId, String injectId, String mitigationId, MitigationInput input) {
    InjectMitigation mitigation = injectMitigation(tenantId, injectId, mitigationId);
    mitigation.setAsset(asset(input.assetId(), tenantId));
    writeContent(mitigation, input, tenantId);
    return mitigationRepository.save(mitigation);
  }

  // -- DELETE --

  public void deleteForAction(String tenantId, String actionId, String mitigationId) {
    mitigationRepository.delete(actionMitigation(tenantId, actionId, mitigationId));
  }

  public void deleteForInject(String tenantId, String injectId, String mitigationId) {
    mitigationRepository.delete(injectMitigation(tenantId, injectId, mitigationId));
  }

  // Not transactional: only called from this class, whose callers already run in a transaction.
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

  // An action template applies to every host, so it names none.
  private void refuseAsset(MitigationInput input) {
    if (input.assetId() != null) {
      throw new BadRequestException("An action mitigation has no asset");
    }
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
}
