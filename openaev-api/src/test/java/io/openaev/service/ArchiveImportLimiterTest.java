package io.openaev.service;

import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

/** The limiter without Spring: each admission opens and ends its own synchronization. */
@DisplayName("the archive import limiter admits imports within its configured number")
class ArchiveImportLimiterTest {

  /** Admits an import on a new thread, in a synchronization ended once the admission returns. */
  private static void admitInOwnSynchronization(ArchiveImportLimiter limiter) throws Exception {
    CompletableFuture.runAsync(
            () -> {
              TransactionSynchronizationManager.initSynchronization();
              try {
                limiter.admitImport();
              } finally {
                TransactionSynchronizationUtils.invokeAfterCompletion(
                    TransactionSynchronizationManager.getSynchronizations(),
                    TransactionSynchronization.STATUS_COMMITTED);
                TransactionSynchronizationManager.clearSynchronization();
              }
            })
        .get(30, TimeUnit.SECONDS);
  }

  @Nested
  @DisplayName("Admission")
  class Admission {

    @Test
    @DisplayName("a caller outside a transaction is refused and takes no slot")
    void given_noSynchronization_should_refuseAndLeaveTheSlotFree() {
      // Arrange
      ArchiveImportLimiter limiter = new ArchiveImportLimiter(1);

      // Act
      Throwable outside = catchThrowable(limiter::admitImport);

      // Assert
      assertInstanceOf(IllegalStateException.class, outside);
      assertDoesNotThrow(() -> admitInOwnSynchronization(limiter));
    }
  }

  @Nested
  @DisplayName("Configuration")
  class Configuration {

    @Test
    @DisplayName("a number of imports at once below 1 is refused at startup")
    void given_noImportAtOnce_should_refuseTheConfiguration() {
      // Act
      Throwable refused = catchThrowable(() -> new ArchiveImportLimiter(0));

      // Assert
      assertInstanceOf(IllegalArgumentException.class, refused);
    }
  }
}
