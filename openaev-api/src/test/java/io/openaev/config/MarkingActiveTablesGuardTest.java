package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards the shipped value of {@code openaev.marking.active-tables}, which the test configuration
 * overrides: the attack-path tables are filtered, and {@code workflow_state_entries} never is.
 */
@DisplayName("The shipped marking activation list")
class MarkingActiveTablesGuardTest {

  private static List<String> shippedActiveTables() throws IOException {
    Properties properties = new Properties();
    Path shipped = Path.of("src/main/resources/application.properties");
    try (InputStream in = Files.newInputStream(shipped)) {
      properties.load(in);
    }
    return Arrays.stream(properties.getProperty("openaev.marking.active-tables").split(","))
        .map(String::trim)
        .toList();
  }

  @Test
  @DisplayName("filters the attack-path rows a reader sees")
  void given_shippedConfiguration_should_filterTheAttackPathTables() throws IOException {
    assertThat(shippedActiveTables())
        .contains("assets", "attackpath_execution", "attackpath_finding");
  }

  @Test
  @DisplayName("never filters the engine's own state: it would silently drop entries")
  void given_shippedConfiguration_should_notFilterTheWorkflowStateEntries() throws IOException {
    assertThat(shippedActiveTables()).doesNotContain("workflow_state_entries");
  }
}
