package io.openaev.utils.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.openaev.IntegrationTest;
import io.openaev.utils.migration.WalLagPacer.WalLag;
import java.sql.Connection;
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
}
