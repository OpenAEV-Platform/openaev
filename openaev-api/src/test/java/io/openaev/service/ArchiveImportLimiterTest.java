package io.openaev.service;

import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import org.springframework.util.unit.DataSize;

/** The limiter without Spring: each admission runs on its own thread, in the scope it names. */
@DisplayName("the archive import limiter admits imports within its configured number")
class ArchiveImportLimiterTest {

  private static final ImportArchiveReader READER =
      new ImportArchiveReader(DataSize.ofMegabytes(20), DataSize.ofMegabytes(100), 10000);

  /** What the thread of the caller holds when it asks for a slot. */
  enum CallerScope {
    NO_SYNCHRONIZATION,
    SYNCHRONIZATION_WITHOUT_TRANSACTION,
    TRANSACTION
  }

  /** Admits an import on a new thread, in a scope ended once the admission returns. */
  private static Throwable admitOnOwnThread(ArchiveImportLimiter limiter, CallerScope scope)
      throws Exception {
    return CompletableFuture.supplyAsync(
            () -> {
              if (scope == CallerScope.NO_SYNCHRONIZATION) {
                return catchThrowable(() -> limiter.admitUpload(0));
              }
              TransactionSynchronizationManager.initSynchronization();
              TransactionSynchronizationManager.setActualTransactionActive(
                  scope == CallerScope.TRANSACTION);
              try {
                return catchThrowable(() -> limiter.admitUpload(0));
              } finally {
                TransactionSynchronizationUtils.invokeAfterCompletion(
                    TransactionSynchronizationManager.getSynchronizations(),
                    TransactionSynchronization.STATUS_COMMITTED);
                TransactionSynchronizationManager.clear();
              }
            })
        .get(30, TimeUnit.SECONDS);
  }

  @Nested
  @DisplayName("Admission")
  class Admission {

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = CallerScope.class,
        names = {"NO_SYNCHRONIZATION", "SYNCHRONIZATION_WITHOUT_TRANSACTION"})
    @DisplayName("a caller outside a transaction is refused and takes no slot")
    void given_noTransaction_should_refuseAndLeaveTheSlotFree(CallerScope scope) throws Exception {
      // Arrange
      ArchiveImportLimiter limiter = new ArchiveImportLimiter(READER, 1);

      // Act
      Throwable outside = admitOnOwnThread(limiter, scope);

      // Assert
      assertInstanceOf(IllegalStateException.class, outside);
      assertNull(admitOnOwnThread(limiter, CallerScope.TRANSACTION));
    }
  }

  @Nested
  @DisplayName("Configuration")
  class Configuration {

    @Test
    @DisplayName("a number of imports at once below 1 is refused at startup")
    void given_noImportAtOnce_should_refuseTheConfiguration() {
      // Act
      Throwable refused = catchThrowable(() -> new ArchiveImportLimiter(READER, 0));

      // Assert
      assertInstanceOf(IllegalArgumentException.class, refused);
    }
  }
}
