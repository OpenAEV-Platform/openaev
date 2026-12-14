package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The tables with frozen marking levels (the attack-path results) are filtered whenever the MARKING
 * feature is on, without being listed in {@code openaev.marking.active-tables}, and cannot be
 * listed there.
 */
@DisplayName("The tables with frozen marking levels")
class MarkingLevelTablesTest extends IntegrationTest {

  @Autowired private MarkedTables markedTables;
  @Autowired private DataSource dataSource;

  @Test
  @DisplayName("are filtered by their levels without being on the activation list")
  void given_featureOn_should_filterTheAttackPathTablesByTheirLevels() {
    // Act / Assert
    for (String table : List.of("attackpath_execution", "attackpath_finding")) {
      assertThat(markedTables.get(table)).as(table).isNotNull();
      assertThat(markedTables.get(table).hasLevels()).as(table).isTrue();
    }
  }

  @Test
  @DisplayName("cannot be listed on the activation list")
  void given_attackPathTableListed_should_failAtStartup() {
    // Arrange
    MarkingFilteringConfig config = new MarkingFilteringConfig();

    // Act / Assert
    assertThatThrownBy(
            () -> config.markedTables(dataSource, "MARKING", List.of("attackpath_execution")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("attackpath_execution");
  }

  @Test
  @DisplayName("are left unfiltered when the feature is off")
  void given_featureOff_should_filterNothing() {
    // Act / Assert
    assertThat(new MarkingFilteringConfig().markedTables(dataSource, "", List.of()).tableNames())
        .isEmpty();
  }
}
