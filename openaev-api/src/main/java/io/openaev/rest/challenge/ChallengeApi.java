package io.openaev.rest.challenge;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static io.openaev.helper.StreamHelper.iterableToSet;

import io.openaev.aop.AccessControl;
import io.openaev.aop.LogExecutionTime;
import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.model.ChallengeFlag.FLAG_TYPE;
import io.openaev.database.raw.RawDocument;
import io.openaev.database.repository.*;
import io.openaev.rest.challenge.form.ChallengeInput;
import io.openaev.rest.challenge.form.ChallengeTryInput;
import io.openaev.rest.challenge.response.ChallengeResult;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.exception.InputValidationException;
import io.openaev.rest.helper.RestBehavior;
import io.openaev.service.ChallengeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class ChallengeApi extends RestBehavior {

  public static final String CHALLENGE_URI = "/api/challenges";
  public static final String TENANT_CHALLENGE_URI = TENANT_PREFIX + "/challenges";

  private final ChallengeRepository challengeRepository;
  private final ChallengeFlagRepository challengeFlagRepository;
  private final TagRepository tagRepository;
  private final DocumentRepository documentRepository;
  private final ChallengeService challengeService;
  private final DocumentService documentService;
  private final TenantWriteScopeResolver writeScopeResolver;

  @GetMapping({CHALLENGE_URI, TENANT_CHALLENGE_URI})
  @Transactional
  @AccessControl(actionPerformed = Action.READ, resourceType = ResourceType.CHALLENGE)
  public Iterable<Challenge> challenges(TxCtx ctx) {
    // The documents are fetch-joined here, so the enrichment does not load them per challenge.
    return challengeService.findAllWithDocumentsAndTags().stream()
        .map(challengeService::enrichChallengeWithExercisesOrScenarios)
        .toList();
  }

  @LogExecutionTime
  @PostMapping({CHALLENGE_URI + "/find", TENANT_CHALLENGE_URI + "/find"})
  @AccessControl(actionPerformed = Action.SEARCH, resourceType = ResourceType.CHALLENGE)
  @Transactional(readOnly = true)
  public List<Challenge> findEndpoints(
      TxCtx ctx, @RequestBody @Valid @NotNull final List<String> challengeIds) {
    if (challengeIds.isEmpty()) {
      return List.of();
    }
    // Returns raw Challenge entities: their documents and tags are loaded inside the scope, as a
    // lazy load during serialization would fail closed to an empty array.
    return this.challengeService.findAllByIdWithDocumentsAndTags(challengeIds);
  }

  @PutMapping({CHALLENGE_URI + "/{challengeId}", TENANT_CHALLENGE_URI + "/{challengeId}"})
  @AccessControl(
      resourceId = "#challengeId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.CHALLENGE)
  @Transactional(rollbackFor = Exception.class)
  public Challenge updateChallenge(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx,
      @PathVariable String challengeId,
      @Valid @RequestBody ChallengeInput input)
      throws InputValidationException {
    challengeService.validateFlags(input.flags());
    Challenge challenge =
        challengeRepository.findById(challengeId).orElseThrow(ElementNotFoundException::new);
    challenge.setTags(
        iterableToSet(
            tagRepository.findAllByIdInTenant(input.tagIds(), challenge.getTenant().getId())));
    challenge.setDocuments(
        documentRepository.findAllByIdInTenant(input.documentIds(), challenge.getTenant().getId()));
    challenge.setUpdateAttributes(input);
    challenge.setUpdatedAt(Instant.now());
    // Clear all flags
    List<ChallengeFlag> challengeFlags = challenge.getFlags();
    challengeFlagRepository.deleteAll(challengeFlags);
    challengeFlags.clear();
    // Add new ones
    input
        .flags()
        .forEach(
            flagInput -> {
              ChallengeFlag challengeFlag = new ChallengeFlag();
              challengeFlag.setType(FLAG_TYPE.valueOf(flagInput.getType()));
              challengeFlag.setValue(flagInput.getValue());
              challengeFlag.setChallenge(challenge);
              challengeFlags.add(challengeFlag);
            });
    Challenge saveChallenge = challengeRepository.save(challenge);
    return challengeService.enrichChallengeWithExercisesOrScenarios(saveChallenge);
  }

  @PostMapping({CHALLENGE_URI, TENANT_CHALLENGE_URI})
  @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.CHALLENGE)
  @Transactional(rollbackFor = Exception.class)
  public Challenge createChallenge(TxCtx ctx, @Valid @RequestBody ChallengeInput input)
      throws InputValidationException {
    challengeService.validateFlags(input.flags());
    String tenantId = writeScopeResolver.tenantForWrite(ctx, null);
    Challenge challenge = new Challenge();
    challenge.setTenant(new Tenant(tenantId));
    challenge.setUpdateAttributes(input);
    challenge.setTags(iterableToSet(tagRepository.findAllByIdInTenant(input.tagIds(), tenantId)));
    challenge.setDocuments(documentRepository.findAllByIdInTenant(input.documentIds(), tenantId));
    List<ChallengeFlag> challengeFlags =
        new ArrayList<>(
            input.flags().stream()
                .map(
                    flagInput -> {
                      ChallengeFlag challengeFlag = new ChallengeFlag();
                      challengeFlag.setType(FLAG_TYPE.valueOf(flagInput.getType()));
                      challengeFlag.setValue(flagInput.getValue());
                      challengeFlag.setChallenge(challenge);
                      return challengeFlag;
                    })
                .toList());
    challenge.setFlags(challengeFlags);
    return challengeRepository.save(challenge);
  }

  @DeleteMapping({CHALLENGE_URI + "/{challengeId}", TENANT_CHALLENGE_URI + "/{challengeId}"})
  @AccessControl(
      resourceId = "#challengeId",
      actionPerformed = Action.DELETE,
      resourceType = ResourceType.CHALLENGE)
  @Transactional(rollbackFor = Exception.class)
  public void deleteChallenge(
      @RequireTenantSelector(singleTenant = true) TxCtx ctx, @PathVariable String challengeId) {
    Challenge challenge =
        challengeRepository.findById(challengeId).orElseThrow(ElementNotFoundException::new);
    challengeRepository.delete(challenge);
  }

  @PostMapping({CHALLENGE_URI + "/{challengeId}/try", TENANT_CHALLENGE_URI + "/{challengeId}/try"})
  @Transactional
  @AccessControl(
      resourceId = "#challengeId",
      actionPerformed = Action.WRITE,
      resourceType = ResourceType.CHALLENGE)
  public ChallengeResult tryChallenge(
      // Unused by the handler body; TenantScopeTransactionAspect reads it to set the tenant scope
      // for this transaction.
      TxCtx ctx, @PathVariable String challengeId, @Valid @RequestBody ChallengeTryInput input)
      throws InputValidationException {
    validateUUID(challengeId);
    return challengeService.tryChallenge(challengeId, input);
  }

  @GetMapping({
    CHALLENGE_URI + "/{challengeId}/documents",
    TENANT_CHALLENGE_URI + "/{challengeId}/documents"
  })
  @AccessControl(
      resourceId = "#challengeId",
      actionPerformed = Action.READ,
      resourceType = ResourceType.CHALLENGE)
  @Operation(summary = "Get the Documents used in a challenge")
  @Transactional
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "The list of Documents used in the Challenge")
      })
  public List<RawDocument> documentsFromChallenge(TxCtx ctx, @PathVariable String challengeId) {
    return documentService.documentsForChallenge(ctx, challengeId);
  }
}
