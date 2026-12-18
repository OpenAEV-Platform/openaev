package io.openaev.service.account;

import static io.openaev.service.account.ReservedServiceAccount.CATALOG_CONNECTOR;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Capability;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@Nested
@DisplayName("Catalog connectors service account")
class CatalogConnectorAccountApproveContentTest {

  @Test
  @DisplayName("given_catalogConnectorAccount_should_holdApproveContent")
  void given_catalogConnectorAccount_should_holdApproveContent() {
    // -- ARRANGE --
    // Collector content is approved automatically, so the account must be able to approve it

    // -- ACT --
    var capabilities = CATALOG_CONNECTOR.access().capabilities();

    // -- ASSERT --
    assertThat(capabilities).contains(Capability.APPROVE_THREAT_ARSENALS);
  }
}
