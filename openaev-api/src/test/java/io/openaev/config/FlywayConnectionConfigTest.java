package io.openaev.config;

import static io.openaev.config.FlywayConnectionConfig.LOGIN_TIMEOUT;
import static io.openaev.config.FlywayConnectionConfig.LOGIN_TIMEOUT_SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

class FlywayConnectionConfigTest {

  @Test
  @DisplayName("Gives the Flyway connection a login timeout")
  void given_noLoginTimeout_should_setDefault() {
    // Arrange
    SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
    FluentConfiguration configuration = new FluentConfiguration().dataSource(dataSource);

    // Act
    new FlywayConnectionConfig().flywayLoginTimeout().customize(configuration);

    // Assert
    assertThat(dataSource.getConnectionProperties())
        .containsEntry(LOGIN_TIMEOUT, LOGIN_TIMEOUT_SECONDS);
  }

  @Test
  @DisplayName("Keeps a login timeout already configured")
  void given_loginTimeout_should_keepIt() {
    // Arrange
    SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
    Properties properties = new Properties();
    properties.setProperty(LOGIN_TIMEOUT, "5");
    dataSource.setConnectionProperties(properties);
    FluentConfiguration configuration = new FluentConfiguration().dataSource(dataSource);

    // Act
    new FlywayConnectionConfig().flywayLoginTimeout().customize(configuration);

    // Assert
    assertThat(dataSource.getConnectionProperties()).containsEntry(LOGIN_TIMEOUT, "5");
  }
}
