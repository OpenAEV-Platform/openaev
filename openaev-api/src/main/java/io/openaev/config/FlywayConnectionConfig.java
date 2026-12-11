package io.openaev.config;

import java.util.Properties;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.AbstractDriverBasedDataSource;

@Configuration
public class FlywayConnectionConfig {

  static final String LOGIN_TIMEOUT = "loginTimeout";
  static final String LOGIN_TIMEOUT_SECONDS = "30";

  /**
   * Flyway opens its own connection from {@code spring.flyway.url}, outside the Hikari pool and its
   * timeouts. Without a login timeout, a database that accepts the TCP connection but never answers
   * (a proxy in front of a stopped server) blocks the startup forever. A {@code loginTimeout} set
   * in the URL still takes precedence.
   */
  @Bean
  FlywayConfigurationCustomizer flywayLoginTimeout() {
    return configuration -> {
      if (configuration.getDataSource() instanceof AbstractDriverBasedDataSource dataSource) {
        Properties properties = new Properties();
        if (dataSource.getConnectionProperties() != null) {
          properties.putAll(dataSource.getConnectionProperties());
        }
        properties.putIfAbsent(LOGIN_TIMEOUT, LOGIN_TIMEOUT_SECONDS);
        dataSource.setConnectionProperties(properties);
      }
    };
  }
}
