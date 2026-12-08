package io.openaev.api.asset;

import io.openaev.database.model.Agent;
import io.openaev.database.model.AssetCategory;
import io.openaev.database.model.AssetLinkType;
import io.openaev.database.model.AssetRelationSource;
import io.openaev.database.repository.AssetRepository;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/** Automatic LOGGED_ON links from the OS account an agent reports at registration. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentSessionLinkService {

  private static final Set<String> SYSTEM_ACCOUNTS =
      Set.of(
          Agent.ADMIN_SYSTEM_UNIX,
          Agent.ADMIN_SYSTEM_WINDOWS.toLowerCase(Locale.ROOT),
          "system",
          "local service",
          "network service");

  private final AssetLinkService assetLinkService;
  private final AssetRepository assetRepository;

  /**
   * Records that {@code account} has a session on {@code endpoint} at {@code seenAt}.
   *
   * @return the id of the identity asset linked, or null when nothing was linked
   */
  public String recordSession(
      String tenantId, String endpointId, String account, Instant seenAt) {
    if (tenantId == null || endpointId == null) {
      return null;
    }
    AccountName name = AccountName.parse(account);
    if (name == null) {
      return null;
    }
    // The full name first; the bare user only matches an identity named without a domain.
    List<String> identities = identitiesNamed(tenantId, endpointId, name.full());
    if (identities.isEmpty() && !name.user().equals(name.full())) {
      identities = identitiesNamed(tenantId, endpointId, name.user());
    }
    if (identities.size() != 1) {
      if (identities.size() > 1) {
        log.debug("Account {} matches several identity assets, no session link", account);
      }
      return null;
    }
    String identityId = identities.getFirst();
    boolean visible =
        assetLinkService.reportLink(
            identityId,
            endpointId,
            AssetLinkType.LOGGED_ON,
            AssetRelationSource.AGENT,
            seenAt == null ? Instant.now() : seenAt);
    return visible ? identityId : null;
  }

  // Two rows at most: a name matching several identities is left alone rather than guessed.
  private List<String> identitiesNamed(String tenantId, String endpointId, String name) {
    return assetRepository.findIdsByCategoryAndLowerName(
        AssetCategory.IDENTITY,
        tenantId,
        endpointId,
        name,
        PageRequest.of(0, 2));
  }

  /**
   * An OS account in lower case: {@code full} as reported ({@code corp\jdoe}, {@code
   * jdoe@corp.io}, {@code admin}) and {@code user} without its domain. The full name is matched
   * against every identity; the bare user only against an identity whose name carries no domain.
   */
  record AccountName(String full, String user) {

    /** The account, or null for a blank or system account. */
    static AccountName parse(String account) {
      if (account == null || account.isBlank()) {
        return null;
      }
      String full = account.trim().toLowerCase(Locale.ROOT);
      String user = full;
      int slash = full.lastIndexOf('\\');
      if (slash >= 0 && slash < full.length() - 1) {
        user = full.substring(slash + 1);
      }
      int at = user.indexOf('@');
      if (at > 0) {
        user = user.substring(0, at);
      }
      if (SYSTEM_ACCOUNTS.contains(full) || SYSTEM_ACCOUNTS.contains(user)) {
        return null;
      }
      return new AccountName(full, user);
    }
  }
}
