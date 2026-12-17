package io.openaev.rest.payload.service;

import static io.openaev.helper.StreamHelper.fromIterable;
import static io.openaev.helper.StreamHelper.iterableToSet;
import static io.openaev.rest.payload.PayloadUtils.validateArchitecture;
import static org.apache.commons.collections4.ListUtils.emptyIfNull;

import com.fasterxml.jackson.databind.node.ArrayNode;
import io.openaev.config.cache.LicenseCacheManager;
import io.openaev.database.model.*;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.database.repository.DomainRepository;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.payload.PayloadUtils;
import io.openaev.rest.payload.form.PayloadUpdateInput;
import io.openaev.service.UserService;
import io.openaev.service.payload.PayloadFieldChangeService;
import io.openaev.service.payload.PayloadLocalVersioning;
import io.openaev.service.payload_approval.PayloadApprovalService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
public class PayloadUpdateService {

  private final PayloadUtils payloadUtils;

  private final PayloadService payloadService;
  private final PayloadLocalVersioning payloadLocalVersioning;
  private final EnterpriseEditionService enterpriseEditionService;
  private final LicenseCacheManager licenseCacheManager;

  private final TagRepository tagRepository;
  private final AttackPatternRepository attackPatternRepository;
  private final DomainRepository domainRepository;
  private final PayloadRepository payloadRepository;

  private final UserService userService;
  private final PayloadApprovalService payloadApprovalService;
  private final PayloadFieldChangeService payloadFieldChangeService;

  /**
   * @param previous the version saved over, when a new one was created; null otherwise
   * @param previousUsages injects and chained steps still on the version the saver may move them
   *     from
   */
  public record PayloadSaveResult(
      Payload payload, InjectorContract injectorContract, Payload previous, int previousUsages) {

    public boolean newVersion() {
      return previous != null;
    }

    public PayloadCreationService.PayloadInjectorContractCreationResult creation() {
      return new PayloadCreationService.PayloadInjectorContractCreationResult(
          payload, injectorContract);
    }
  }

  @Transactional(rollbackFor = Exception.class)
  public PayloadCreationService.PayloadInjectorContractCreationResult updatePayload(
      String payloadId, PayloadUpdateInput input) {
    return save(payloadId, input).creation();
  }

  /**
   * Same as {@link #updatePayload}, telling whether a new version was created and, when it is
   * approved at once, which approved version it replaces and how many usages that one still has.
   */
  @Transactional(rollbackFor = Exception.class)
  public PayloadSaveResult saveVersion(String payloadId, PayloadUpdateInput input) {
    return save(payloadId, input);
  }

  private PayloadSaveResult save(String payloadId, PayloadUpdateInput input) {
    if (enterpriseEditionService.isEnterpriseLicenseInactive(
        licenseCacheManager.getEnterpriseEditionInfo())) {
      input.setDetectionRemediations(null);
    }

    Payload payload =
        this.payloadRepository.findById(payloadId).orElseThrow(ElementNotFoundException::new);
    // Same guard as PayloadCreationService: callers converting action inputs (threat arsenal
    // update) can carry null id collections, which findAllById rejects with "Ids must not be
    // null". An absent collection means "no associations".
    List<AttackPattern> attackPatterns =
        fromIterable(
            attackPatternRepository.findAllByIdInTenant(
                emptyIfNull(input.getAttackPatternsIds()), payload.getTenant().getId()));
    return update(input, payload, attackPatterns);
  }

  /**
   * Payload drafts: what saving this content would change in the version, field by field, without
   * saving anything. The caller runs it in a read-only transaction: the candidate is never stored.
   */
  public ArrayNode contentChanges(String payloadId, PayloadUpdateInput input) {
    if (enterpriseEditionService.isEnterpriseLicenseInactive(
        licenseCacheManager.getEnterpriseEditionInfo())) {
      input.setDetectionRemediations(null);
    }
    Payload current =
        (Payload)
            Hibernate.unproxy(
                this.payloadRepository
                    .findById(payloadId)
                    .orElseThrow(ElementNotFoundException::new));
    String tenantId = current.getTenant().getId();
    Payload candidate = payloadService.generateDuplicatedPayload(current);
    candidate.setTenant(current.getTenant());
    payloadUtils.copyProperties(input.withoutChildIds(), candidate);
    List<AttackPattern> attackPatterns =
        fromIterable(
            attackPatternRepository.findAllByIdInTenant(
                emptyIfNull(input.getAttackPatternsIds()), tenantId));
    return payloadFieldChangeService.between(
        current, payloadFieldChangeService.attackPatternsOf(current), candidate, attackPatterns);
  }

  /**
   * Payload drafts: rewrites a rejected version with the content fixed in its draft, keeping its
   * number, and sends it for approval again. Only a rejected version can be rewritten: it never
   * ran, and nothing can run it until it is approved.
   */
  @Transactional(rollbackFor = Exception.class)
  public PayloadSaveResult rework(String payloadId, PayloadUpdateInput input) {
    if (enterpriseEditionService.isEnterpriseLicenseInactive(
        licenseCacheManager.getEnterpriseEditionInfo())) {
      input.setDetectionRemediations(null);
    }
    Payload current =
        (Payload)
            Hibernate.unproxy(
                this.payloadRepository
                    .findById(payloadId)
                    .orElseThrow(ElementNotFoundException::new));
    if (current.isManaged() || current.isCustomized()) {
      throw new BadRequestException("Payload " + payloadId + " cannot be changed in place.");
    }
    if (current.getApprovalStatus() != Payload.PAYLOAD_APPROVAL_STATUS.REJECTED) {
      throw new BadRequestException(
          "Payload " + payloadId + " is not rejected: publish its draft as a new version.");
    }
    PayloadType payloadType = PayloadType.fromString(current.getType());
    validateArchitecture(payloadType.key, input.getExecutionArch());
    String tenantId = current.getTenant().getId();
    payloadUtils.validateDocumentArguments(input.getArguments(), current.getArguments(), tenantId);
    List<AttackPattern> attackPatterns =
        fromIterable(
            attackPatternRepository.findAllByIdInTenant(
                emptyIfNull(input.getAttackPatternsIds()), tenantId));
    Payload reworked = updateInPlace(input, current);
    reworked.setLastModifiedBy(userService.currentUserOrNull());
    Payload saved = payloadRepository.save(reworked);
    // Decided before the contract is synchronised, as for a new version: the synchronisation
    // leaves the payload detached, so a later status change would not be written.
    payloadApprovalService.resubmit(saved, saved.getLastModifiedBy());
    return new PayloadSaveResult(saved, synchronise(saved, input, attackPatterns), null, 0);
  }

  private PayloadSaveResult update(
      PayloadUpdateInput input, Payload existingPayload, List<AttackPattern> attackPatterns) {
    PayloadType payloadType = PayloadType.fromString(existingPayload.getType());
    validateArchitecture(payloadType.key, input.getExecutionArch());

    // Validated against the request's own arguments, before copyProperties: copyProperties sets
    // the arguments straight onto the managed entity below, so a refusal after that point would
    // still leave Hibernate's dirty checking holding the cross-tenant value to flush.
    String tenantId = existingPayload.getTenant().getId();
    payloadUtils.validateDocumentArguments(
        input.getArguments(), existingPayload.getArguments(), tenantId);

    Payload current = (Payload) Hibernate.unproxy(existingPayload);
    Payload payload =
        payloadLocalVersioning
            .newVersion(current, input, attackPatterns)
            .orElseGet(() -> updateInPlace(input, current));
    boolean newVersion = payload != current;
    // Null outside an authenticated request (system flows): an unknown modifier, never a stale one.
    payload.setLastModifiedBy(userService.currentUserOrNull());

    Payload saved = payloadRepository.save(payload);
    if (newVersion) {
      // Decided before the contract is synchronised: the synchronisation leaves the payload
      // detached, so a later status change would not be written.
      payloadApprovalService.onWrite(
          saved, saved.getLastModifiedBy(), PayloadApproval.ORIGIN.UPDATE);
    }
    InjectorContract injectorContract = synchronise(saved, input, attackPatterns);
    if (!newVersion) {
      return new PayloadSaveResult(saved, injectorContract, null, 0);
    }
    // The saver is asked to move the injects only when the new version is approved at once; a
    // pending version is offered to them by the approver who approves it.
    return payloadApprovalService
        .moveOffer(saved)
        .map(offer -> new PayloadSaveResult(saved, injectorContract, offer.from(), offer.usages()))
        .orElseGet(() -> new PayloadSaveResult(saved, injectorContract, current, 0));
  }

  private InjectorContract synchronise(
      Payload saved, PayloadUpdateInput input, List<AttackPattern> attackPatterns) {
    return payloadService.synchroniseInjectorContractBasedOnPayload(
        saved,
        attackPatterns,
        iterableToSet(
            domainRepository.findAllByIdInTenant(
                emptyIfNull(input.getDomainIds()), saved.getTenant().getId())),
        iterableToSet(
            tagRepository.findAllByIdInTenant(
                emptyIfNull(input.getTagIds()), saved.getTenant().getId())));
  }

  private Payload updateInPlace(PayloadUpdateInput input, Payload payload) {
    payloadUtils.copyProperties(input, payload);
    // Somehow, loading tags can create a detached error on detection remediation.
    // Detaching the collection before and reattaching it after bypass the issue
    List<DetectionRemediation> originalDrs = new ArrayList<>(payload.getDetectionRemediations());
    payload.setDetectionRemediations(Collections.emptyList());
    payload.setDetectionRemediations(originalDrs);
    return payload;
  }
}
