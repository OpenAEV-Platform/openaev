package io.openaev.service.threat_arsenal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.api.threat_arsenal.dto.PayloadDraftOutput;
import io.openaev.api.threat_arsenal.dto.PayloadDraftRenameInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalAction;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionCreateInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionUpdateInput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.model.PayloadApproval;
import io.openaev.database.model.PayloadDraft;
import io.openaev.database.model.User;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.service.UserService;
import io.openaev.service.content.ContentHistoryService;
import io.openaev.service.payload.PayloadDraftService;
import io.openaev.service.payload.PayloadVersionService;
import io.openaev.service.payload_approval.PayloadApprovalService;
import io.openaev.service.tenants.TenantService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;

/**
 * Payload drafts of a Threat Arsenal action: versions not published yet, never usable. A draft
 * starts from any version of the action; saving it changes no version number. Publishing it saves a
 * new version from the version it started from, numbered as any update and approved or pending as
 * any update. A draft of a rejected version fixes that version: publishing it sends the same
 * version, same number, for approval again. A draft of a new action belongs to no payload yet:
 * publishing it creates the action and its first version.
 */
@Service
@RequiredArgsConstructor
public class ThreatArsenalDraftService {

  private final InjectorContractService injectorContractService;
  private final PayloadDraftService payloadDraftService;
  private final ThreatArsenalService threatArsenalService;
  private final ContentHistoryService contentHistoryService;
  private final UserService userService;
  private final PayloadApprovalService payloadApprovalService;
  private final PayloadVersionService payloadVersionService;
  private final TenantService tenantService;
  private final ObjectMapper mapper;

  /** The drafts of the action (of all its versions), last changed first. */
  public List<PayloadDraftOutput> drafts(String actionId) {
    Payload version = editableVersion(actionId);
    return payloadDraftService.findDrafts(version.getIdentity()).stream()
        .map(this::output)
        .toList();
  }

  /**
   * Starts a draft from the action's version, with the editor's content. A rejected version is
   * fixed in place: at most one draft fixes it.
   */
  public PayloadDraftOutput create(String actionId, JsonNode content, String name) {
    Payload version = editableVersion(actionId);
    boolean rework = version.getApprovalStatus() == Payload.PAYLOAD_APPROVAL_STATUS.REJECTED;
    if (rework && payloadDraftService.isReworked(version)) {
      throw new BadRequestException(
          "Version " + version.getVersion() + " is already being fixed in a draft.");
    }
    PayloadDraft draft = new PayloadDraft();
    draft.setTenant(version.getIdentity().getTenant());
    draft.setIdentity(version.getIdentity());
    draft.setSource(version);
    draft.setSourceVersion(version.getVersion());
    draft.setRework(rework ? version : null);
    draft.setName(
        name == null || name.isBlank()
            ? defaultName(version.getIdentity().getId(), version.getVersion())
            : uniqueName(version.getIdentity().getId(), name, null));
    User user = userService.currentUserOrNull();
    draft.setCreatedBy(user);
    write(draft, content, user);
    PayloadDraft saved = payloadDraftService.save(draft);
    contentHistoryService.payloadDraftCreated(version, rework, saved.getName());
    return output(saved);
  }

  /** Saves the editor's content in the draft: no version number changes. */
  public PayloadDraftOutput save(String actionId, String draftId, JsonNode content, String name) {
    PayloadDraft draft = draftOf(actionId, draftId);
    if (name != null && !name.isBlank()) {
      draft.setName(uniqueName(draft.getIdentity().getId(), name, draft.getId()));
    }
    write(draft, content, userService.currentUserOrNull());
    return output(payloadDraftService.save(draft));
  }

  /** Renames the draft: the name stays unique among the drafts of the action, case ignored. */
  public PayloadDraftOutput rename(String actionId, String draftId, String name) {
    PayloadDraft draft = draftOf(actionId, draftId);
    draft.setName(uniqueName(draft.getIdentity().getId(), name, draft.getId()));
    return output(payloadDraftService.save(draft));
  }

  /** Drops the draft. No version changes; a rejected version it fixed stays rejected. */
  public void discard(String actionId, String draftId) {
    PayloadDraft draft = draftOf(actionId, draftId);
    Payload from = draft.getRework() != null ? draft.getRework() : draft.getSource();
    if (from != null) {
      contentHistoryService.payloadDraftDiscarded(
          (Payload) Hibernate.unproxy(from), draft.getName());
    }
    payloadDraftService.delete(draft);
  }

  /**
   * Publishes the draft with the editor's content: a new version from the version it started from,
   * or, for a draft fixing a rejected version, that version sent again. The draft is gone after.
   */
  public ThreatArsenalAction publish(
      String actionId, String draftId, ThreatArsenalActionUpdateInput input) {
    PayloadDraft draft = draftOf(actionId, draftId);
    ThreatArsenalAction result;
    if (draft.getRework() != null) {
      result = threatArsenalService.rework(actionOf(draft.getRework()), input);
    } else if (draft.getSource() != null) {
      result = threatArsenalService.update(actionOf(draft.getSource()), input, true);
    } else {
      throw new BadRequestException(
          "The version this draft started from was deleted: start a draft from another version.");
    }
    payloadDraftService.delete(draft);
    return result;
  }

  // -- NEW ACTIONS --

  /** The drafts of new actions of the tenant, last changed first. */
  public List<PayloadDraftOutput> newActionDrafts() {
    return payloadDraftService.findNewActionDrafts().stream().map(this::output).toList();
  }

  /** Saves the Create form as the draft of a new action: no action, no version yet. */
  public PayloadDraftOutput createNewActionDraft(String tenantId, JsonNode content) {
    PayloadDraft draft = new PayloadDraft();
    draft.setTenant(tenantService.findById(tenantId));
    User user = userService.currentUserOrNull();
    draft.setCreatedBy(user);
    write(draft, content, user);
    draft.setName(newActionName(content));
    return output(payloadDraftService.save(draft));
  }

  /** Saves the draft of a new action: still no version. */
  public PayloadDraftOutput saveNewActionDraft(String draftId, JsonNode content) {
    PayloadDraft draft = payloadDraftService.findNewActionDraft(draftId);
    write(draft, content, userService.currentUserOrNull());
    draft.setName(newActionName(content));
    return output(payloadDraftService.save(draft));
  }

  /** Drops the draft of a new action. */
  public void discardNewActionDraft(String draftId) {
    payloadDraftService.delete(payloadDraftService.findNewActionDraft(draftId));
  }

  /**
   * Publishes the draft of a new action: creates the action and its first version, approved at once
   * for a holder of Approve content, pending otherwise. The draft is gone after.
   */
  public ThreatArsenalAction publishNewActionDraft(
      TxCtx ctx, String draftId, ThreatArsenalActionCreateInput input) {
    PayloadDraft draft = payloadDraftService.findNewActionDraft(draftId);
    ThreatArsenalAction result = threatArsenalService.create(ctx, input);
    payloadDraftService.delete(draft);
    return result;
  }

  // The action's payload version, if it can have drafts: a local payload, not a catalogue version
  // (read-only) nor a customized one (changed through its overrides).
  private Payload editableVersion(String actionId) {
    InjectorContract contract = injectorContractService.injectorContract(actionId);
    if (contract.getPayload() == null) {
      throw new BadRequestException("Action " + actionId + " has no payload: it has no versions.");
    }
    Payload version = (Payload) Hibernate.unproxy(contract.getPayload());
    if (PayloadVersionService.isManaged(version) || version.getIdentity().isVariant()) {
      throw new BadRequestException(
          "Action " + actionId + " is read-only here: duplicate or customize it to change it.");
    }
    return version;
  }

  // "Draft from v1.0.0", or "Draft 2 from v1.0.0" and so on when taken: the frontend suggests the
  // same names.
  private String defaultName(String identityId, String sourceVersion) {
    String from = sourceVersion == null ? "" : " from v" + sourceVersion;
    String name = "Draft" + from;
    for (int n = 2; payloadDraftService.isNameTaken(identityId, name, null); n++) {
      name = "Draft " + n + from;
    }
    return name;
  }

  private String uniqueName(String identityId, String name, String excludedDraftId) {
    String trimmed = name.trim();
    if (trimmed.isEmpty()) {
      throw new BadRequestException("A draft needs a name.");
    }
    if (trimmed.length() > PayloadDraftRenameInput.MAX_NAME_LENGTH) {
      throw new BadRequestException(
          "A draft name has at most " + PayloadDraftRenameInput.MAX_NAME_LENGTH + " characters.");
    }
    if (payloadDraftService.isNameTaken(identityId, trimmed, excludedDraftId)) {
      throw new BadRequestException(
          "A draft of this action is already named \"" + trimmed + "\": choose another name.");
    }
    return trimmed;
  }

  // A new action's draft is named after the action it will create.
  private static String newActionName(JsonNode content) {
    String name = content == null ? null : content.path("action_name").asText(null);
    if (name == null || name.isBlank()) {
      return "Untitled draft";
    }
    String trimmed = name.trim();
    return trimmed.length() > PayloadDraftRenameInput.MAX_NAME_LENGTH
        ? trimmed.substring(0, PayloadDraftRenameInput.MAX_NAME_LENGTH)
        : trimmed;
  }

  private PayloadDraft draftOf(String actionId, String draftId) {
    return payloadDraftService.findDraft(editableVersion(actionId).getIdentity(), draftId);
  }

  private String actionOf(Payload version) {
    return injectorContractService.findByPayload((Payload) Hibernate.unproxy(version)).getId();
  }

  private void write(PayloadDraft draft, JsonNode content, User user) {
    try {
      draft.setContent(mapper.writeValueAsString(content));
    } catch (JsonProcessingException e) {
      throw new BadRequestException("The draft content is not valid JSON.");
    }
    draft.setUpdatedBy(user);
    draft.setUpdatedByName(user != null ? user.getNameOrEmail() : null);
    draft.setUpdatedAt(Instant.now());
  }

  private PayloadDraftOutput output(PayloadDraft draft) {
    JsonNode content;
    try {
      content = mapper.readTree(draft.getContent());
    } catch (JsonProcessingException e) {
      content = mapper.createObjectNode();
    }
    Payload source = unproxy(draft.getSource());
    Payload rework = unproxy(draft.getRework());
    String sourceActionId = source == null ? null : actionIdOf(source).orElse(null);
    String reworkReason =
        rework == null
            ? null
            : payloadApprovalService
                .latest(rework.getId())
                .filter(e -> e.getStatus() == Payload.PAYLOAD_APPROVAL_STATUS.REJECTED)
                .map(PayloadApproval::getComment)
                .orElse(null);
    return new PayloadDraftOutput(
        draft.getId(),
        draft.getName(),
        sourceActionId,
        draft.getSourceVersion(),
        rework != null,
        reworkReason,
        actionToOpen(draft, rework, sourceActionId),
        draft.getIdentity() == null,
        content,
        draft.getUpdatedByName(),
        draft.getCreatedAt(),
        draft.getUpdatedAt());
  }

  // The version it fixes, else the one it started from, else the payload's latest version.
  private String actionToOpen(PayloadDraft draft, Payload rework, String sourceActionId) {
    if (draft.getIdentity() == null) {
      return null;
    }
    if (rework != null) {
      return actionIdOf(rework).orElse(null);
    }
    if (sourceActionId != null) {
      return sourceActionId;
    }
    return Optional.ofNullable(draft.getIdentity().getLatestPayloadId())
        .map(payloadVersionService::findById)
        .flatMap(this::actionIdOf)
        .orElse(null);
  }

  private Optional<String> actionIdOf(Payload version) {
    return injectorContractService.findOptionalByPayload(version).map(InjectorContract::getId);
  }

  private static Payload unproxy(Payload payload) {
    return payload == null ? null : (Payload) Hibernate.unproxy(payload);
  }
}
