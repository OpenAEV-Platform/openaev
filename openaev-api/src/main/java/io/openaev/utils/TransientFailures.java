package io.openaev.utils;

import io.openaev.aop.lock.LockAcquisitionException;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.util.List;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

/** Tells a failure that the same call may not meet again from one it would meet every time. */
public final class TransientFailures {

  private static final List<Class<? extends Throwable>> TRANSIENT_TYPES =
      List.of(
          LockAcquisitionException.class,
          CannotCreateTransactionException.class,
          TransientDataAccessException.class,
          RecoverableDataAccessException.class,
          DataAccessResourceFailureException.class,
          SQLTransientException.class,
          SQLRecoverableException.class);

  /** PostgreSQL error classes and codes of a passing failure. */
  private static final List<String> TRANSIENT_SQL_STATES =
      List.of(
          "08", // connection lost
          "23505", // row created by a concurrent request, found by the next attempt
          "25P03", // idle transaction ended by the server
          "40", // serialization failure or deadlock
          "53", // out of resources
          "55P03", // lock not available
          "57"); // stopped by an operator, a restart or a timeout

  private TransientFailures() {}

  /** True when the failure, or any of its causes, comes from a passing state of the platform. */
  public static boolean isTransient(Throwable failure) {
    return ExceptionUtils.getThrowableList(failure).stream()
        .anyMatch(
            cause ->
                TRANSIENT_TYPES.stream().anyMatch(type -> type.isInstance(cause))
                    || (cause instanceof SQLException sql && hasTransientState(sql)));
  }

  private static boolean hasTransientState(SQLException e) {
    String state = e.getSQLState();
    return state != null && TRANSIENT_SQL_STATES.stream().anyMatch(state::startsWith);
  }
}
