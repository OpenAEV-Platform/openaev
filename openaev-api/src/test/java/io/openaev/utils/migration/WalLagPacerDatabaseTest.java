package io.openaev.utils.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.zaxxer.hikari.HikariDataSource;
import io.openaev.IntegrationTest;
import io.openaev.utils.migration.WalLagPacer.WalLag;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DisplayName("WalLagPacer on the server: the lag query and the connection it leaves")
class WalLagPacerDatabaseTest extends IntegrationTest {

  @Autowired private DataSource dataSource;

  @Nested
  @DisplayName("The lag query")
  class LagQuery {

    @Test
    @DisplayName(
        "It reads no lag and no hidden replica on a primary without a replica or archiving")
    void given_primaryWithoutReplicaOrArchiving_should_readNoLag() throws SQLException {
      // Arrange
      try (Connection connection = dataSource.getConnection()) {
        // Act
        WalLag lag = WalLagPacer.walLag(connection, null);

        // Assert
        assertThat(lag).isEqualTo(new WalLag(0, 0));
      }
    }
  }

  @Nested
  @DisplayName("The connection")
  class TheConnection {

    @Test
    @DisplayName("In autocommit mode it rolls nothing back and stays in autocommit mode")
    void given_autocommitConnection_should_rollNothingBack() throws SQLException {
      // Arrange
      try (Connection connection = spy(dataSource.getConnection())) {
        connection.setAutoCommit(true);

        // Act
        WalLagPacer.start(connection, "injects_statuses").await();

        // Assert
        verify(connection, never()).rollback();
        assertThat(connection.getAutoCommit()).isTrue();
      }
    }

    @Test
    @DisplayName("Outside autocommit mode each read ends its transaction with a rollback")
    void given_transactionalConnection_should_endEachReadsTransaction() throws SQLException {
      // Arrange
      try (Connection connection = spy(dataSource.getConnection())) {
        connection.setAutoCommit(false);

        // Act
        WalLagPacer.start(connection, "injects_statuses").await();

        // Assert: one rollback for the first WAL file read, one for the lag read
        verify(connection, times(2)).rollback();
      }
    }
  }

  @Nested
  @DisplayName("The connection check")
  class ConnectionCheck {

    @Test
    @DisplayName("An open connection is alive")
    void given_openConnection_should_beAlive() throws SQLException {
      // Arrange
      try (Connection connection = dataSource.getConnection()) {
        // Act + Assert
        assertThat(WalLagPacer.isAlive(connection)).isTrue();
      }
    }

    @Test
    @DisplayName("A closed connection is dead, and a read on it is a connection error")
    void given_closedConnection_should_beDead() throws SQLException {
      // Arrange
      // A raw driver connection, as a migration holds: the pool's closed proxy has no SQLSTATE
      HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
      Connection connection =
          DriverManager.getConnection(pool.getJdbcUrl(), pool.getUsername(), pool.getPassword());
      connection.close();

      // Act + Assert
      assertThat(WalLagPacer.isAlive(connection)).isFalse();
      assertThatThrownBy(() -> WalLagPacer.walLag(connection, null))
          .isInstanceOfSatisfying(
              SQLException.class, e -> assertThat(e.getSQLState()).startsWith("08"));
    }
  }
}
