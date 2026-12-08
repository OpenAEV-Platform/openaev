package io.openaev.service.asset;

import static io.openaev.helper.StreamHelper.iterableToSet;

import io.openaev.api.asset.AssetMarkingsService;
import io.openaev.database.model.Action;
import io.openaev.database.model.Asset;
import io.openaev.database.model.AssetCategory;
import io.openaev.database.model.CredentialSecretReference;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AiTargetRepository;
import io.openaev.database.repository.TagRepository;
import io.openaev.rest.asset.ai_targets.form.AiTargetInput;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import io.openaev.service.credential.CredentialService;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class AiTargetService {

  private final AiTargetRepository aiTargetRepository;
  private final TagRepository tagRepository;
  private final CredentialService credentialService;
  private final AssetMarkingsService assetMarkingsService;
  private final PermissionService permissionService;
  private final UserService userService;

  // -- CREATE --

  public Asset createAiTarget(String tenantId, AiTargetInput input) {
    Asset aiTarget = new Asset();
    aiTarget.setTenant(new Tenant(tenantId));
    return aiTargetRepository.save(applyInput(aiTarget, input));
  }

  // -- UPDATE --

  public Asset updateAiTarget(String aiTargetId, AiTargetInput input) {
    Asset aiTarget =
        aiTargetRepository.findAiTargetById(aiTargetId).orElseThrow(ElementNotFoundException::new);
    return aiTargetRepository.save(applyInput(aiTarget, input));
  }

  private Asset applyInput(Asset aiTarget, AiTargetInput input) {
    aiTarget.setUpdateAttributes(input);
    assetMarkingsService.markAsset(aiTarget.getTenant().getId(), aiTarget, input.getMarkingIds());
    CredentialSecretReference current = aiTarget.getAiTargetCredential();
    String credentialId = input.getAiTargetCredentialId();
    if (current == null || !current.getId().equals(credentialId)) {
      aiTarget.setAiTargetCredential(
          apiTokenCredential(aiTarget.getTenant().getId(), credentialId));
    }
    aiTarget.setCategory(AssetCategory.AI_TARGET);
    aiTarget.setTags(
        iterableToSet(
            tagRepository.findAllByIdInTenant(input.getTagIds(), aiTarget.getTenant().getId())));
    return aiTarget;
  }

  private CredentialSecretReference apiTokenCredential(String tenantId, String credentialId) {
    if (credentialId == null) {
      return null;
    }
    if (!permissionService.holdsInTenant(
        tenantId,
        userService.currentUser(),
        caller ->
            permissionService.hasPermission(
                caller, Optional.empty(), credentialId, ResourceType.CREDENTIAL, Action.READ))) {
      throw new ForbiddenException("The caller may not use this credential");
    }
    CredentialSecretReference credential =
        credentialService.getCredentialById(tenantId, credentialId);
    if (credential.getCredentialAuthMethod()
        != CredentialSecretReference.CREDENTIAL_AUTH_METHOD.API_TOKEN) {
      throw new BadRequestException("An AI target needs an API token credential");
    }
    return credential;
  }
}
