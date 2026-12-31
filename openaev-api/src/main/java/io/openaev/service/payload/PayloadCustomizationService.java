package io.openaev.service.payload;

import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.service.AuthorService;
import io.openaev.utils.StringUtils;
import java.util.ArrayList;
import java.util.HashSet;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Customized copies of Filigran payloads: a local payload that stays linked to the Filigran version
 * it is built from. A copy never takes a newer Filigran version: to follow one, customize that
 * version again.
 */
@Service
@RequiredArgsConstructor
@Transactional(rollbackFor = Exception.class)
public class PayloadCustomizationService {

  public static final String NOT_FILIGRAN = "Only a Filigran payload can be customized";
  public static final String REVOKED = "A revoked version cannot be customized";
  public static final String NOT_CUSTOMIZED = "This action is not a customized copy";

  private final PayloadVersionService payloadVersionService;
  private final PayloadService payloadService;
  private final AuthorService authorService;

  // -- READ --

  /** The action of the Filigran version the copy is built from. */
  @Transactional(readOnly = true)
  public InjectorContract customization(String tenantId, String actionId) {
    Payload current =
        customized(payloadOf(payloadVersionService.payloadAction(tenantId, actionId)));
    return payloadVersionService.versionAction(tenantId, current.getBase().getId());
  }

  // -- CREATE --

  public InjectorContract customize(String tenantId, String actionId) {
    InjectorContract action = payloadVersionService.payloadAction(tenantId, actionId);
    Payload base = payloadOf(action);
    if (!base.isManaged()) {
      throw new BadRequestException(NOT_FILIGRAN);
    }
    if (base.isRevoked()) {
      throw new BadRequestException(REVOKED);
    }
    Payload copy = payloadService.generateDuplicatedPayload(base);
    copy.setName(StringUtils.customizedString(base.getName()));
    copy.setBase(base);
    authorService.authorByCurrentUser(copy);
    return payloadService
        .saveWithContract(
            copy,
            new ArrayList<>(action.getAttackPatterns()),
            new HashSet<>(action.getDomains()),
            new HashSet<>(action.getTags()))
        .injectorContract();
  }

  private static Payload payloadOf(InjectorContract action) {
    return (Payload) Hibernate.unproxy(action.getPayload());
  }

  private static Payload customized(Payload payload) {
    if (!payload.isCustomized()) {
      throw new BadRequestException(NOT_CUSTOMIZED);
    }
    return payload;
  }
}
