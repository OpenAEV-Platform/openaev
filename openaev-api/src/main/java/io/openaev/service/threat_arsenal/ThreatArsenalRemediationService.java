package io.openaev.service.threat_arsenal;

import static io.openaev.api.threat_arsenal.ThreatArsenalRemediationMapper.copyContent;
import static io.openaev.database.model.guidance.GuidanceAuthor.AI_OUTDATED;
import static io.openaev.database.model.guidance.GuidanceAuthor.HUMAN;

import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationInput;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.remediation.ThreatArsenalRemediation;
import io.openaev.database.repository.ThreatArsenalRemediationRepository;
import io.openaev.ee.EnterpriseEditionException;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The remediation of a threat arsenal action, written in the threat arsenal form only. */
@Service
@RequiredArgsConstructor
public class ThreatArsenalRemediationService {

  private final ThreatArsenalRemediationRepository threatArsenalRemediationRepository;
  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;
  private final InjectorContractService injectorContractService;
  private final PreviewFeatureService previewFeatureService;

  // -- LIST --

  @Transactional(readOnly = true)
  public Optional<ThreatArsenalRemediation> findForAction(InjectorContract action) {
    return threatArsenalRemediationRepository.findByTenantIdAndInjectorContractId(
        action.getTenant().getId(), action.getId());
  }

  /**
   * The remediation to show to the user. Empty while the MITIGATION_REMEDIATION preview feature is
   * off, or without an Enterprise Edition license: the remediation stays saved, but is not sent.
   */
  @Transactional(readOnly = true)
  public Optional<ThreatArsenalRemediation> findVisibleForAction(InjectorContract action) {
    if (!isFeatureEnabled() || isLicenseInactive()) {
      return Optional.empty();
    }
    return findForAction(action);
  }

  // -- UPDATE --

  /**
   * Creates or replaces the remediation of the action. Does nothing when the input is absent, when
   * the MITIGATION_REMEDIATION preview feature is off, or when the input is the same as the saved
   * one. A change of content makes the remediation human-written.
   *
   * @throws EnterpriseEditionException when a remediation is sent without an Enterprise Edition
   *     license
   */
  @Transactional(rollbackFor = Exception.class)
  public void saveForAction(InjectorContract action, ThreatArsenalRemediationInput input) {
    if (input == null || !isFeatureEnabled()) {
      return;
    }
    if (isLicenseInactive()) {
      throw new EnterpriseEditionException("Enterprise Edition license required");
    }
    ThreatArsenalRemediation written = newRemediation(action);
    copyContent(input, written);
    Optional<ThreatArsenalRemediation> existing = findForAction(action);
    if (existing.isPresent() && hasSameContent(existing.get(), written)) {
      return;
    }
    ThreatArsenalRemediation target = existing.orElse(written);
    copyContent(input, target);
    target.setAuthor(HUMAN);
    threatArsenalRemediationRepository.save(target);
  }

  /**
   * Copies the remediation of one action onto another, for a new version or a duplicate. An
   * AI-written remediation is marked outdated, since the action it was written for changed. Does
   * nothing when the target already has one.
   */
  @Transactional(rollbackFor = Exception.class)
  public void copyToAction(InjectorContract from, InjectorContract to) {
    Optional<ThreatArsenalRemediation> source = findForAction(from);
    if (source.isEmpty() || findForAction(to).isPresent()) {
      return;
    }
    ThreatArsenalRemediation copy = newRemediation(to);
    copyContent(source.get(), copy);
    copy.setAuthor(source.get().getAuthor() == HUMAN ? HUMAN : AI_OUTDATED);
    threatArsenalRemediationRepository.save(copy);
  }

  // -- DELETE --

  @Transactional(rollbackFor = Exception.class)
  public void deleteForAction(String actionId) {
    findForAction(injectorContractService.injectorContract(actionId))
        .ifPresent(threatArsenalRemediationRepository::delete);
  }

  private boolean isFeatureEnabled() {
    return previewFeatureService.isFeatureEnabled(PreviewFeature.MITIGATION_REMEDIATION);
  }

  private boolean isLicenseInactive() {
    return enterpriseEditionService.isEnterpriseLicenseInactive(
        licenseCacheManager.getEnterpriseEditionInfo());
  }

  private ThreatArsenalRemediation newRemediation(InjectorContract action) {
    ThreatArsenalRemediation remediation = new ThreatArsenalRemediation();
    remediation.setTenant(action.getTenant());
    remediation.setInjectorContract(action);
    return remediation;
  }

  private boolean hasSameContent(ThreatArsenalRemediation a, ThreatArsenalRemediation b) {
    return Objects.equals(a.getTitle(), b.getTitle())
        && Objects.equals(a.getSummary(), b.getSummary())
        && Objects.equals(a.getImpact(), b.getImpact())
        && Objects.equals(a.getRollback(), b.getRollback())
        && Objects.equals(a.getPrerequisites(), b.getPrerequisites())
        && Objects.equals(a.getSteps(), b.getSteps())
        && Objects.equals(a.getReferences(), b.getReferences())
        && a.getBaseCriticality() == b.getBaseCriticality();
  }
}
