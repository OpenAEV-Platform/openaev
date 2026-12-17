package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static io.openaev.migration.MigrationTestHelper.withConnection;
import static io.openaev.utils.fixtures.CatalogConnectorFixture.createDefaultCatalogConnectorManagedByXtmComposer;
import static io.openaev.utils.fixtures.ConnectorInstanceFixture.createConnectorInstanceConfiguration;
import static io.openaev.utils.fixtures.ConnectorInstanceFixture.createDefaultConnectorInstance;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Collector;
import io.openaev.database.model.ConnectorInstancePersisted;
import io.openaev.database.model.ConnectorType;
import io.openaev.utils.fixtures.CollectorFixture;
import io.openaev.utils.fixtures.composers.CatalogConnectorComposer;
import io.openaev.utils.fixtures.composers.CollectorComposer;
import io.openaev.utils.fixtures.composers.ConnectorInstanceComposer;
import io.openaev.utils.fixtures.composers.ConnectorInstanceConfigurationComposer;
import io.openaev.utils.mockUser.WithMockUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Verifies the backfill of the collector to connector instance relation: a collector named by an
 * instance configuration gets that instance, a collector named by none keeps no instance, and a
 * rerun changes nothing. The test transaction ({@code @Transactional}) rolls the rows back.
 */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Migration V6_20261205150000000: link collectors to their connector instance")
class LinkCollectorsToConnectorInstanceMigrationTest extends IntegrationTest {

  @Autowired private V6_20261205150000000__Link_collectors_to_connector_instance migration;
  @Autowired private CollectorComposer collectorComposer;
  @Autowired private CatalogConnectorComposer catalogConnectorComposer;
  @Autowired private ConnectorInstanceComposer connectorInstanceComposer;
  @Autowired private ConnectorInstanceConfigurationComposer connectorInstanceConfigurationComposer;

  @Test
  @DisplayName("Given collectors without the relation should backfill it, a rerun is a no-op")
  void given_collectorsWithoutTheRelation_should_backfillIt() throws Exception {
    // Arrange
    Collector deployed = collector("collector-migration-deployed");
    Collector unmanaged = collector("collector-migration-unmanaged");
    ConnectorInstancePersisted instance = createDefaultConnectorInstance();
    connectorInstanceComposer
        .forConnectorInstance(instance)
        .withCatalogConnector(
            catalogConnectorComposer.forCatalogConnector(
                createDefaultCatalogConnectorManagedByXtmComposer(deployed.getName())))
        .withConnectorInstanceConfiguration(
            connectorInstanceConfigurationComposer.forConnectorInstanceConfiguration(
                createConnectorInstanceConfiguration(
                    ConnectorType.COLLECTOR.getIdKeyName(), deployed.getId())))
        .persist();
    entityManager.flush();
    execute("UPDATE collectors SET collector_connector_instance = NULL");

    // Act
    runMigration();
    runMigration();

    // Assert
    assertThat(instanceOf(deployed)).isEqualTo(instance.getId());
    assertThat(instanceOf(unmanaged)).isNull();
  }

  private Collector collector(String name) {
    return collectorComposer
        .forCollector(CollectorFixture.createDefaultCollector(name))
        .persist()
        .get();
  }

  private String instanceOf(Collector collector) {
    String[] instanceId = new String[1];
    withConnection(
        entityManager,
        connection -> {
          try (var statement =
              connection.prepareStatement(
                  "SELECT collector_connector_instance FROM collectors"
                      + " WHERE collector_id = ? AND tenant_id = ?")) {
            statement.setString(1, collector.getId());
            statement.setString(2, collector.getTenantId());
            try (var resultSet = statement.executeQuery()) {
              resultSet.next();
              instanceId[0] = resultSet.getString(1);
            }
          }
        });
    return instanceId[0];
  }

  private void runMigration() {
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
  }

  private void execute(String sql) {
    withConnection(
        entityManager,
        connection -> {
          try (var statement = connection.createStatement()) {
            statement.execute(sql);
          }
        });
  }
}
