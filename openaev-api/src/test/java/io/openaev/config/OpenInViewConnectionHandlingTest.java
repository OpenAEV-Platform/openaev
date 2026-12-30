package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Open-in-view keeps an {@link EntityManager} bound to the request thread until the request ends. A
 * request that streams (an XTM One SSE relay) lasts as long as the stream, and by default Spring
 * has Hibernate hold the connection of the session until it closes: one pooled connection per open
 * stream. The setting under test makes the session hand it back after each transaction.
 */
@DisplayName("A session open for the whole request and the connection it holds")
class OpenInViewConnectionHandlingTest {

  private static final String SETTING = "spring.jpa.properties.hibernate.connection.handling_mode";

  /** The value the platform ships: the test resources shadow the main file on the classpath. */
  private static String configuredSetting() throws IOException {
    Properties properties = new Properties();
    try (InputStream in =
        Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
      properties.load(in);
    }
    return properties.getProperty(SETTING);
  }

  private static int connectionsHeldBetweenTransactions(String handlingMode) {
    int[] held = new int[1];
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class))
        .withPropertyValues(
            "spring.datasource.url=jdbc:h2:mem:open_in_view_conn_"
                + handlingMode
                + ";DB_CLOSE_DELAY=-1",
            SETTING + "=" + handlingMode)
        .run(
            context -> {
              EntityManagerFactory factory = context.getBean(EntityManagerFactory.class);
              HikariDataSource pool = context.getBean(HikariDataSource.class);
              EntityManager session = factory.createEntityManager();
              // What the open-in-view interceptor does at the start of a request.
              TransactionSynchronizationManager.bindResource(
                  factory, new EntityManagerHolder(session));
              try {
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                    .executeWithoutResult(
                        status -> session.createNativeQuery("select 1").getSingleResult());
                held[0] = pool.getHikariPoolMXBean().getActiveConnections();
              } finally {
                TransactionSynchronizationManager.unbindResource(factory);
                session.close();
              }
            });
    return held[0];
  }

  @Test
  @DisplayName("holds no connection once the transaction is over, with the platform's setting")
  void releasesTheConnectionAfterTheTransaction() throws IOException {
    String shipped = configuredSetting();
    assertThat(shipped).as("the platform ships the setting").isNotBlank();
    assertThat(connectionsHeldBetweenTransactions(shipped)).isZero();
  }

  @Test
  @DisplayName("would hold it with Spring's default: the test can tell the two apart")
  void holdsTheConnectionWithSpringsDefault() {
    assertThat(connectionsHeldBetweenTransactions("DELAYED_ACQUISITION_AND_HOLD")).isEqualTo(1);
  }
}
