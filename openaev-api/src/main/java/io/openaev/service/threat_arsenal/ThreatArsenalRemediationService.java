package io.openaev.service.threat_arsenal;

import static io.openaev.api.threat_arsenal.ThreatArsenalRemediationMapper.copyContent;
import static io.openaev.database.model.guidance.GuidanceAuthor.HUMAN;
import static io.openaev.database.model.guidance.GuidanceAuthor.OUTDATED;

import io.openaev.api.threat_arsenal.dto.ThreatArsenalRemediationInput;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.guidance.GuidanceAuthor;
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
   * Copies the remediation of an action onto its new version, marked outdated whoever wrote it: the
   * content of the action changed, so the remediation may no longer fit. Does nothing when the new
   * version already has one.
   */
  @Transactional(rollbackFor = Exception.class)
  public void copyToNewVersion(InjectorContract from, InjectorContract to) {
    findForAction(from).ifPresent(source -> copy(source, to, OUTDATED));
  }

  /**
   * Copies the remediation of an action onto its duplicate, with the same author: the duplicate has
   * the same content. Does nothing when the duplicate already has one.
   */
  @Transactional(rollbackFor = Exception.class)
  public void copyToDuplicate(InjectorContract from, InjectorContract to) {
    findForAction(from).ifPresent(source -> copy(source, to, source.getAuthor()));
  }

  // -- DELETE --

  @Transactional(rollbackFor = Exception.class)
  public void deleteForAction(String tenantId, String actionId) {
    findForAction(injectorContractService.injectorContractInTenant(actionId, tenantId))
        .ifPresent(threatArsenalRemediationRepository::delete);
  }

  private boolean isFeatureEnabled() {
    return previewFeatureService.isFeatureEnabled(PreviewFeature.MITIGATION_REMEDIATION);
  }

  // Not transactional: only called from this class, whose callers already run in a transaction.
  private Optional<ThreatArsenalRemediation> findForAction(InjectorContract action) {
    return threatArsenalRemediationRepository.findByTenantIdAndInjectorContractId(
        action.getTenant().getId(), action.getId());
  }

  private boolean isLicenseInactive() {
    return enterpriseEditionService.isEnterpriseLicenseInactive(
        licenseCacheManager.getEnterpriseEditionInfo());
  }

  private void copy(ThreatArsenalRemediation source, InjectorContract to, GuidanceAuthor author) {
    if (findForAction(to).isPresent()) {
      return;
    }
    ThreatArsenalRemediation copy = newRemediation(to);
    copyContent(source, copy);
    copy.setAuthor(author);
    threatArsenalRemediationRepository.save(copy);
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
        && a.getPatchStatus() == b.getPatchStatus()
        && Objects.equals(a.getNoPatchReason(), b.getNoPatchReason())
        && Objects.equals(a.getPrerequisites(), b.getPrerequisites())
        && Objects.equals(a.getSteps(), b.getSteps())
        && Objects.equals(a.getReferences(), b.getReferences())
        && a.getBaseCriticality() == b.getBaseCriticality();
  }
}
