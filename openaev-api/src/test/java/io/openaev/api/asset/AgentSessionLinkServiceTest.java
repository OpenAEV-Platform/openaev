package io.openaev.api.asset;

import static io.openaev.api.asset.AssetOptionsApi.TENANT_ASSET_URI;
import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.api.asset.dto.AssetLinkInput;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.AssetCategory;
import io.openaev.database.model.AssetLinkType;
import io.openaev.database.model.Endpoint;
import io.openaev.service.asset.AgentSessionLinkListener;
import io.openaev.service.asset.AgentSessionReported;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Automatic LOGGED_ON links from the account an agent runs as. */
@Transactional
@WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
@TestPropertySource(properties = "openaev.enabled-dev-features=MARKING")
@DisplayName("Agent session links")
class AgentSessionLinkServiceTest extends IntegrationTest {

  private static final String LINKS_URI =
      TENANT_ASSET_URI.replace("{tenantId}", DEFAULT_TENANT_UUID) + "/{assetId}/links";

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private AgentSessionLinkService sessions;
  @PersistenceContext private EntityManager entityManager;

  private JdbcTemplate jdbc;
  private Endpoint host;
  private Endpoint account;
  private String accountName;

  @BeforeEach
  void setUp() {
    jdbc = new JdbcTemplate(dataSource);
    endpointComposer.reset();
    host = endpoint("session-host-" + UUID.randomUUID(), null);
    accountName = "svc-" + UUID.randomUUID();
    account = endpoint(accountName, AssetCategory.IDENTITY);
    entityManager.flush();
  }

  @Nested
  @DisplayName("Matching the account to an identity")
  class Matching {

    @Test
    @DisplayName("given a domain account and an identity without domain, should link and refresh")
    void given_domainAccountAndBareIdentity_should_linkThenRefresh() {
      // Arrange
      Instant first = Instant.parse("2026-11-23T10:00:00Z");
      Instant second = Instant.parse("2026-11-23T11:00:00Z");

      // Act
      String linked = record("CORP\\" + accountName.toUpperCase(), first);
      record(accountName, second);

      // Assert
      assertThat(linked).isEqualTo(account.getId());
      assertThat(linkColumn("asset_link_source", String.class)).isEqualTo("AGENT");
      assertThat(linkColumn("asset_link_last_seen_at", Timestamp.class))
          .isEqualTo(Timestamp.from(second));
    }

    @Test
    @DisplayName("given an identity of one domain, should not link the same user of another domain")
    void given_identityOfOneDomain_should_notLinkAnotherDomain() {
      // Arrange
      String user = "jdoe-" + UUID.randomUUID();
      Endpoint corp = endpoint("CORP\\" + user, AssetCategory.IDENTITY);
      entityManager.flush();

      // Act
      String other = record("OTHER\\" + user, Instant.now());
      String same = record("corp\\" + user, Instant.now());

      // Assert
      assertThat(other).isNull();
      assertThat(same).isEqualTo(corp.getId());
    }

    @Test
    @DisplayName("given a local account, should not link a domain identity with the same user")
    void given_localAccount_should_notLinkADomainIdentity() {
      // Arrange
      String user = "admin-" + UUID.randomUUID();
      endpoint("CORP\\" + user, AssetCategory.IDENTITY);
      entityManager.flush();

      // Act
      String linked = record(user, Instant.now());

      // Assert
      assertThat(linked).isNull();
      assertThat(storedLinks()).isZero();
    }

    @Test
    @DisplayName("given a system account or no matching identity, should link nothing")
    void given_systemOrUnknownAccount_should_linkNothing() {
      // Act and assert
      assertThat(record("root", Instant.now())).isNull();
      assertThat(record("NT AUTHORITY\\SYSTEM", Instant.now())).isNull();
      assertThat(record("nobody-" + UUID.randomUUID(), Instant.now())).isNull();
      assertThat(storedLinks()).isZero();
    }
  }

  @Nested
  @DisplayName("A person wins over the agent")
  class PersonWins {

    @Test
    @DisplayName("given a person removed the automatic link, should not restore it")
    void given_manualRemoval_should_notRestoreTheLink() throws Exception {
      // Arrange
      record(accountName, Instant.now());
      entityManager.flush();
      mvc.perform(
              delete(
                      LINKS_URI + "/{linkedAssetId}/{linkType}",
                      account.getId(),
                      host.getId(),
                      "LOGGED_ON")
                  .with(csrf()))
          .andExpect(status().isOk());

      // Act
      String again = record(accountName, Instant.now());

      // Assert
      assertThat(again).isNull();
      mvc.perform(get(LINKS_URI, host.getId()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("given a manual link, should leave it untouched, last seen time included")
    void given_manualLink_should_stayUntouched() throws Exception {
      // Arrange
      mvc.perform(
              post(LINKS_URI, account.getId())
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      asJsonString(new AssetLinkInput(host.getId(), AssetLinkType.LOGGED_ON))))
          .andExpect(status().isOk());

      // Act
      record(accountName, Instant.now());

      // Assert
      assertThat(linkColumn("asset_link_source", String.class)).isEqualTo("MANUAL");
      assertThat(linkColumn("asset_link_last_seen_at", Timestamp.class)).isNull();
    }
  }

  @Nested
  @DisplayName("Account names")
  class AccountNames {

    @Test
    @DisplayName("given a domain or UPN account, should keep the full name and the bare user")
    void given_domainOrUpnAccount_should_keepFullNameAndUser() {
      // Act and assert
      assertThat(AgentSessionLinkService.AccountName.parse("CORP\\Alice"))
          .isEqualTo(new AgentSessionLinkService.AccountName("corp\\alice", "alice"));
      assertThat(AgentSessionLinkService.AccountName.parse("alice@corp.io"))
          .isEqualTo(new AgentSessionLinkService.AccountName("alice@corp.io", "alice"));
    }

    @Test
    @DisplayName("given a system or blank account, should give nothing")
    void given_systemOrBlankAccount_should_giveNothing() {
      // Act and assert
      assertThat(AgentSessionLinkService.AccountName.parse("root")).isNull();
      assertThat(AgentSessionLinkService.AccountName.parse("CORP\\SYSTEM")).isNull();
      assertThat(AgentSessionLinkService.AccountName.parse("  ")).isNull();
    }
  }

  @Test
  @DisplayName("given the session link fails, should never fail the registration")
  void given_failingSessionLink_should_notPropagate() {
    // Arrange
    TenantScopedTransaction tx = mock(TenantScopedTransaction.class);
    doThrow(new IllegalStateException("boom"))
        .when(tx)
        .executeNew(any(TxCtx.class), org.mockito.ArgumentMatchers.<Runnable>any());
    AgentSessionLinkListener listener = new AgentSessionLinkListener(sessions, tx);

    // Act and assert
    assertThatCode(
            () ->
                listener.onAgentSessionReported(
                    new AgentSessionReported(
                        DEFAULT_TENANT_UUID, host.getId(), accountName, Instant.now())))
        .doesNotThrowAnyException();
  }

  private String record(String reported, Instant seenAt) {
    return sessions.recordSession(host.getTenant().getId(), host.getId(), reported, seenAt);
  }

  private <T> T linkColumn(String column, Class<T> type) {
    entityManager.flush();
    return jdbc.queryForObject(
        "SELECT "
            + column
            + " FROM assets_links WHERE asset_id = ? AND linked_asset_id = ?"
            + " AND asset_link_type = 'LOGGED_ON'",
        type,
        account.getId(),
        host.getId());
  }

  private Endpoint endpoint(String name, AssetCategory category) {
    Endpoint endpoint = EndpointFixture.createEndpoint(name);
    endpoint.setName(name);
    if (category != null) {
      endpoint.setCategory(category);
    }
    return endpointComposer.forEndpoint(endpoint).persist().get();
  }

  private int storedLinks() {
    entityManager.flush();
    Integer count =
        jdbc.queryForObject(
            "SELECT count(*) FROM assets_links WHERE linked_asset_id = ?",
            Integer.class,
            host.getId());
    return count == null ? 0 : count;
  }
}
