package io.openaev.migration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.migration.V6_20261214100100000__Convert_chained_run_markings_to_paths.MarkingColumn;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Migration V6_20261214100100000: the swap of a marking column")
class ConvertChainedRunMarkingsToPathsLockRetryTest {

  private static final MarkingColumn COLUMN =
      new MarkingColumn("attackpath_finding", "marking_levels", "marking_levels_paths");
  private static final String RENAME =
      "ALTER TABLE attackpath_finding RENAME COLUMN marking_levels_paths TO marking_levels";

  private final V6_20261214100100000__Convert_chained_run_markings_to_paths migration =
      new V6_20261214100100000__Convert_chained_run_markings_to_paths(List.of(COLUMN), 1L, "1s", 0);

  @Mock private Connection connection;
  @Mock private Statement statement;

  @Test
  @DisplayName("a deadlock rolls the swap back and runs it again")
  void given_deadlockOnFirstAttempt_should_rollBackAndSwapAgain() throws Exception {
    // Arrange
    when(connection.createStatement()).thenReturn(statement);
    AtomicInteger lockRequests = new AtomicInteger();
    when(statement.execute(anyString()))
        .thenAnswer(
            invocation -> {
              String sql = invocation.getArgument(0);
              if (sql.startsWith("LOCK TABLE") && lockRequests.incrementAndGet() == 1) {
                throw new SQLException("deadlock detected", "40P01");
              }
              return false;
            });

    // Act
    migration.swap(connection, COLUMN);

    // Assert
    verify(connection, times(1)).rollback();
    verify(connection, times(1)).commit();
    verify(statement, times(1)).execute(RENAME);
  }

  @Test
  @DisplayName(
      "a failure that is not a SQL error between the drop and the rename rolls the swap back")
  void given_unexpectedFailureAfterTheDrop_should_rollBackWithoutCommitting() throws Exception {
    // Arrange
    when(connection.createStatement()).thenReturn(statement);
    IllegalStateException failure = new IllegalStateException("driver failure");
    when(statement.execute(anyString()))
        .thenAnswer(
            invocation -> {
              if (((String) invocation.getArgument(0)).contains("RENAME COLUMN")) {
                throw failure;
              }
              return false;
            });

    // Act / Assert
    assertThatThrownBy(() -> migration.swap(connection, COLUMN)).isSameAs(failure);
    verify(connection, times(1)).rollback();
    verify(connection, never()).commit();
    verify(connection).setAutoCommit(true);
  }
}
