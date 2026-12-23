package io.openaev.service;

import io.openaev.exception.ImportArchiveLimitException;
import io.openaev.exception.ImportCapacityReachedException;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Admits an uploaded archive: its file size first, then a slot among the configured number of
 * archive imports at once. An import holds its slot until its transaction ends: what it reads from
 * the archive stays in memory until the objects it creates are written.
 */
@Component
public class ArchiveImportLimiter {

  public static final String MAX_CONCURRENT_IMPORTS_KEY =
      "openaev.import.archive.max-concurrent-imports";

  private final ImportArchiveReader archiveReader;
  private final int maxConcurrentImports;
  private final Semaphore slots;

  /**
   * @throws IllegalArgumentException when the configured number is below 1: the application does
   *     not start
   */
  public ArchiveImportLimiter(
      ImportArchiveReader archiveReader,
      @Value("${" + MAX_CONCURRENT_IMPORTS_KEY + ":2}") int maxConcurrentImports) {
    if (maxConcurrentImports < 1) {
      throw new IllegalArgumentException(MAX_CONCURRENT_IMPORTS_KEY + " must be at least 1");
    }
    this.archiveReader = archiveReader;
    this.maxConcurrentImports = maxConcurrentImports;
    this.slots = new Semaphore(maxConcurrentImports);
  }

  /**
   * Checks the file size of an uploaded archive, then takes a slot for the import of the current
   * transaction, released when the transaction ends, committed or rolled back. A transaction that
   * holds a slot takes no second one; a new transaction it opens takes its own.
   *
   * @throws ImportArchiveLimitException when the file is larger than the archive file size, before
   *     a slot is taken
   * @throws ImportCapacityReachedException at once when every slot is taken
   * @throws IllegalStateException when no transaction with synchronization is active on this
   *     thread, before any slot is taken
   */
  public void admitUpload(long uploadBytes) {
    archiveReader.checkArchiveSize(uploadBytes);
    takeSlot();
  }

  private void takeSlot() {
    if (!TransactionSynchronizationManager.isSynchronizationActive()
        || !TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("An archive import runs in a transaction");
    }
    if (TransactionSynchronizationManager.hasResource(this)) {
      return;
    }
    if (!slots.tryAcquire()) {
      throw new ImportCapacityReachedException(maxConcurrentImports);
    }
    TransactionSynchronizationManager.bindResource(this, Boolean.TRUE);
    TransactionSynchronizationManager.registerSynchronization(new SlotRelease());
  }

  private final class SlotRelease implements TransactionSynchronization {

    @Override
    public void suspend() {
      TransactionSynchronizationManager.unbindResourceIfPossible(ArchiveImportLimiter.this);
    }

    @Override
    public void resume() {
      TransactionSynchronizationManager.unbindResourceIfPossible(ArchiveImportLimiter.this);
      TransactionSynchronizationManager.bindResource(ArchiveImportLimiter.this, Boolean.TRUE);
    }

    @Override
    public void afterCompletion(int status) {
      TransactionSynchronizationManager.unbindResourceIfPossible(ArchiveImportLimiter.this);
      slots.release();
    }
  }
}
