package io.openaev.migration;

import static io.openaev.migration.MigrationTestHelper.contextOn;
import static io.openaev.migration.MigrationTestHelper.withConnection;
import static io.openaev.utils.fixtures.CustomDashboardFixture.createDefaultCustomDashboard;
import static io.openaev.utils.fixtures.WidgetFixture.creatTemporalWidgetWithTimeRange;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Widget;
import io.openaev.engine.api.HistogramInterval;
import io.openaev.engine.api.WidgetConfigurationWithSeries;
import io.openaev.utils.CustomDashboardTimeRange;
import io.openaev.utils.fixtures.composers.CustomDashboardComposer;
import io.openaev.utils.fixtures.composers.WidgetComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** The test transaction ({@code @Transactional}) rolls back. */
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Migration V6_20261207220000000: repoint imported widgets from endpoint to asset")
class RepointImportedWidgetsFromEndpointToAssetMigrationTest extends IntegrationTest {

  @Autowired
  private V6_20261207220000000__Repoint_imported_widgets_from_endpoint_to_asset migration;

  @Autowired private CustomDashboardComposer customDashboardComposer;
  @Autowired private WidgetComposer widgetComposer;

  @Test
  @DisplayName(
      "given a starter pack widget on the endpoint entity, should repoint it to asset and leave"
          + " the other entities and titles as they are")
  void given_starterPackEndpointWidget_should_repointItToAsset() {
    // Arrange
    Widget starterPack = widget("endpoint", "endpoints");
    Widget vulnerableEndpoint = widget("vulnerable-endpoint", "endpoints");
    Widget userTitled = widget("asset", "My endpoints");
    customDashboardComposer
        .forCustomDashboard(createDefaultCustomDashboard())
        .withWidget(widgetComposer.forWidget(starterPack))
        .withWidget(widgetComposer.forWidget(vulnerableEndpoint))
        .withWidget(widgetComposer.forWidget(userTitled))
        .persist();
    entityManager.flush();
    String vulnerableEndpointBefore = config(vulnerableEndpoint);
    String userTitledBefore = config(userTitled);

    // Act
    migrate();
    migrate();

    // Assert
    assertThat(config(starterPack))
        .contains("\"values\": [\"asset\"]")
        .contains("\"title\": \"assets\"")
        .contains("\"name\": \"assets\"")
        .doesNotContain("\"endpoint\"")
        .doesNotContain("\"endpoints\"");
    assertThat(config(vulnerableEndpoint)).isEqualTo(vulnerableEndpointBefore);
    assertThat(config(userTitled)).isEqualTo(userTitledBefore);
  }

  @Test
  @DisplayName(
      "given a base_entity filter listing endpoint more than once, should repoint every occurrence")
  void given_endpointListedTwice_should_repointEveryOccurrence() {
    // Arrange
    Widget widget = widget("endpoint", "endpoints");
    ((WidgetConfigurationWithSeries) widget.getWidgetConfiguration())
        .getSeries()
        .getFirst()
        .getFilter()
        .getFilters()
        .getFirst()
        .setValues(List.of("endpoint", "inject", "endpoint"));
    customDashboardComposer
        .forCustomDashboard(createDefaultCustomDashboard())
        .withWidget(widgetComposer.forWidget(widget))
        .persist();
    entityManager.flush();

    // Act
    migrate();

    // Assert
    assertThat(config(widget))
        .contains("\"values\": [\"asset\", \"inject\", \"asset\"]")
        .doesNotContain("\"endpoint\"");
  }

  private Widget widget(String entity, String title) {
    Widget widget =
        creatTemporalWidgetWithTimeRange(
            CustomDashboardTimeRange.ALL_TIME, "base_created_at", HistogramInterval.day, entity);
    WidgetConfigurationWithSeries config =
        (WidgetConfigurationWithSeries) widget.getWidgetConfiguration();
    config.setTitle(title);
    config.getSeries().getFirst().setName(title);
    return widget;
  }

  private void migrate() {
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
  }

  private String config(Widget widget) {
    String[] config = new String[1];
    withConnection(
        entityManager,
        connection -> {
          try (var statement =
              connection.prepareStatement(
                  "SELECT widget_config::text FROM widgets WHERE widget_id = ?")) {
            statement.setString(1, widget.getId());
            try (var resultSet = statement.executeQuery()) {
              resultSet.next();
              config[0] = resultSet.getString(1);
            }
          }
        });
    return config[0];
  }
}
