package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import java.io.InputStream;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

// These settings travel as driver properties: a misspelt key is ignored without any error, and the
// test application.properties shadows the main one, so both files are checked.
@DisplayName("Database connection bounds")
class IdleTransactionTimeoutTest extends IntegrationTest {

  private static final String PREFIX = "spring.datasource.hikari.data-source-properties.";
  private static final List<String> BOUNDS = List.of("options", "socketTimeout", "tcpKeepAlive");

  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private Environment environment;

  @DisplayName("Given a pooled connection, should carry the idle transaction timeout to PostgreSQL")
  @Test
  void given_pooled_connection_should_carry_the_idle_transaction_timeout_to_postgresql() {
    // Arrange
    String options = environment.getRequiredProperty(PREFIX + "options");
    String configured = options.substring(options.indexOf('=') + 1);

    // Act
    String applied =
        jdbcTemplate.queryForObject("SHOW idle_in_transaction_session_timeout", String.class);

    // Assert
    assertThat(applied).isEqualTo(configured);
  }

  @DisplayName("Given the main configuration, should declare the same connection bounds as tests")
  @Test
  void given_main_configuration_should_declare_the_same_connection_bounds_as_tests()
      throws Exception {
    // Arrange
    Properties main = new Properties();
    URL mainFile =
        Collections.list(getClass().getClassLoader().getResources("application.properties"))
            .stream()
            .filter(url -> !url.getPath().contains("test-classes"))
            .findFirst()
            .orElseThrow();
    try (InputStream in = mainFile.openStream()) {
      main.load(in);
    }

    // Act & Assert
    for (String bound : BOUNDS) {
      assertThat(main.getProperty(PREFIX + bound))
          .as(PREFIX + bound)
          .isNotBlank()
          .isEqualTo(environment.getProperty(PREFIX + bound));
    }
  }
}
