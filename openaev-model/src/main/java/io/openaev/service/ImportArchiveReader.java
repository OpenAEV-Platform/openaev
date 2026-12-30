package io.openaev.service;

import io.openaev.exception.ImportArchiveLimitException;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.zip.ZipFile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

/** Reads the entries of an uploaded import archive within the configured limits. */
@Component
public class ImportArchiveReader {

  public static final String MAX_ENTRY_SIZE_KEY = "openaev.import.archive.max-entry-size";
  public static final String MAX_TOTAL_SIZE_KEY = "openaev.import.archive.max-total-size";
  public static final String MAX_ENTRIES_KEY = "openaev.import.archive.max-entries";

  // The array an entry is assembled in holds at most this many bytes (JDK soft maximum).
  public static final long ENTRY_ARRAY_CEILING_BYTES = Integer.MAX_VALUE - 8L;

  private static final int BUFFER_SIZE = 8192;
  // Headers, end record, comment, and what compression adds to content it cannot shrink.
  public static final long HEADER_BYTES_PER_ENTRY = 1024;
  public static final long ARCHIVE_OVERHEAD_BYTES = 1024 * 1024;

  private final long maxEntryBytes;
  private final long maxTotalBytes;
  private final int maxEntries;
  private final long maxArchiveBytes;
  private final long maxNameChars;

  /**
   * @throws IllegalArgumentException when the entry size, the total size or the entry count is
   *     below 1, when the smaller of the entry size and the total size is past what the array an
   *     entry is read into holds, or when the total size plus the allowance of the archive file
   *     ceiling is past what a long holds: the application does not start. The sizes also have to
   *     fit the heap.
   */
  public ImportArchiveReader(
      @Value("${" + MAX_ENTRY_SIZE_KEY + ":20MB}") DataSize maxEntrySize,
      @Value("${" + MAX_TOTAL_SIZE_KEY + ":100MB}") DataSize maxTotalSize,
      @Value("${" + MAX_ENTRIES_KEY + ":10000}") int maxEntries) {
    requireAtLeastOne(MAX_ENTRY_SIZE_KEY, maxEntrySize.toBytes());
    requireAtLeastOne(MAX_TOTAL_SIZE_KEY, maxTotalSize.toBytes());
    requireAtLeastOne(MAX_ENTRIES_KEY, maxEntries);
    if (Math.min(maxEntrySize.toBytes(), maxTotalSize.toBytes()) > ENTRY_ARRAY_CEILING_BYTES) {
      throw new IllegalArgumentException(
          MAX_ENTRY_SIZE_KEY
              + " or "
              + MAX_TOTAL_SIZE_KEY
              + " must be at most "
              + ENTRY_ARRAY_CEILING_BYTES
              + " bytes");
    }
    this.maxEntryBytes = maxEntrySize.toBytes();
    this.maxTotalBytes = maxTotalSize.toBytes();
    this.maxEntries = maxEntries;
    this.maxArchiveBytes = archiveCeiling(maxTotalBytes, maxEntries);
    this.maxNameChars = maxEntries * HEADER_BYTES_PER_ENTRY;
  }

  private static void requireAtLeastOne(String key, long value) {
    if (value < 1) {
      throw new IllegalArgumentException(key + " must be at least 1");
    }
  }

  private static long archiveCeiling(long totalBytes, int entries) {
    try {
      return Math.addExact(
          Math.addExact(totalBytes, entries * HEADER_BYTES_PER_ENTRY), ARCHIVE_OVERHEAD_BYTES);
    } catch (ArithmeticException tooLarge) {
      throw new IllegalArgumentException(
          MAX_TOTAL_SIZE_KEY
              + " plus the allowance for "
              + MAX_ENTRIES_KEY
              + " entry headers and the archive overhead must be at most "
              + Long.MAX_VALUE
              + " bytes",
          tooLarge);
    }
  }

  /**
   * @throws ImportArchiveLimitException when an archive file of this many bytes is larger than the
   *     total size, plus the header allowance of each allowed entry, plus the archive overhead
   */
  public void checkArchiveSize(long archiveBytes) {
    if (archiveBytes > maxArchiveBytes) {
      throw new ImportArchiveLimitException(
          "The archive file is larger than " + maxArchiveBytes + " bytes");
    }
  }

  /** Creates the empty staging file; on a POSIX file system only its owner can access it. */
  public File createStaging(String prefix) throws IOException {
    return Files.createTempFile(prefix, ".zip").toFile();
  }

  /**
   * Copies the archive into the staging file and closes the stream, then opens the copy. The copy
   * counts its bytes: opening reads the whole central directory into memory.
   *
   * @throws ImportArchiveLimitException as soon as the copy passes the archive file size, the rest
   *     of the stream is not read; or when the opened copy lists more entries than the limit,
   *     directories included, before any entry is read
   * @throws IOException when the stream fails to close, before the copy is opened
   */
  public ZipFile openArchive(InputStream archive, File staging) throws IOException {
    try (archive;
        OutputStream copy = Files.newOutputStream(staging.toPath())) {
      byte[] buffer = new byte[BUFFER_SIZE];
      long copied = 0;
      int read;
      while ((read = archive.read(buffer)) != -1) {
        copied += read;
        checkArchiveSize(copied);
        copy.write(buffer, 0, read);
      }
    }
    ZipFile zip = openStaged(staging);
    try {
      checkEntries(zip.size());
    } catch (ImportArchiveLimitException refused) {
      closeAfterFailure(zip, refused);
      throw refused;
    }
    return zip;
  }

  /**
   * Bounds the headers a reader builds when it opens this archive: each one starts with the
   * signature counted here. The same bytes inside an entry count too.
   *
   * @throws ImportArchiveLimitException when the signatures are more than the entry limit
   */
  public void checkDirectoryRecords(byte[] archive) {
    ByteBuffer bytes = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN);
    long records = 0;
    for (int offset = 0; offset <= archive.length - Integer.BYTES; offset++) {
      if (bytes.getInt(offset) == ZipFile.CENSIG) {
        records++;
        checkEntries(records);
      }
    }
  }

  /** Closes the resource; a failure to close is added to {@code failure} as suppressed. */
  public void closeAfterFailure(Closeable resource, Exception failure) {
    try {
      resource.close();
    } catch (IOException closing) {
      failure.addSuppressed(closing);
    }
  }

  // Package-private so a test can count how the opened file is read.
  ZipFile openStaged(File staging) throws IOException {
    return new ZipFile(staging);
  }

  private void checkEntries(long entries) {
    if (entries > maxEntries) {
      throw new ImportArchiveLimitException(
          "The archive holds more than " + maxEntries + " entries");
    }
  }

  public Budget newBudget() {
    return new Budget(new byte[BUFFER_SIZE]);
  }

  /** A budget that has counted {@code entries} entries, so a test reaches the largest counts. */
  Budget newBudget(long entries) {
    Budget budget = newBudget();
    budget.entries = entries;
    return budget;
  }

  /** What one archive has read so far. */
  public final class Budget {

    private final byte[] buffer;
    private long totalBytes;
    private long entries;
    private long nameChars;

    private Budget(byte[] buffer) {
      this.buffer = buffer;
    }

    /**
     * @throws ImportArchiveLimitException as soon as the entry, the archive or the entry count
     *     passes its limit; the rest of the entry is not read
     */
    public byte[] readEntry(InputStream entry) throws IOException {
      ByteArrayOutputStream content = new ByteArrayOutputStream();
      transfer(entry, content);
      return content.toByteArray();
    }

    /**
     * Moving past an entry expands it as much as reading it, so it counts against the same limits.
     *
     * @throws ImportArchiveLimitException as soon as the entry, the archive or the entry count
     *     passes its limit
     */
    public void skipEntry(InputStream entry) throws IOException {
      transfer(entry, OutputStream.nullOutputStream());
    }

    /**
     * A budget that starts from what this one has read, so it stops when what both have read
     * reaches a limit. It reads through the buffer of this budget: read with it only between the
     * reads of this budget.
     */
    public Budget probe() {
      Budget probe = new Budget(buffer);
      probe.entries = entries;
      probe.totalBytes = totalBytes;
      probe.nameChars = nameChars;
      return probe;
    }

    /**
     * Takes over what {@code probe} read, for entries that nothing else reads. Valid only for a
     * probe made by this budget, when nothing has been read on this budget since.
     */
    public void absorb(Budget probe) {
      entries = probe.entries;
      totalBytes = probe.totalBytes;
      nameChars = probe.nameChars;
    }

    /**
     * Counts the names of a stream archive, which no file size check bounds.
     *
     * @throws ImportArchiveLimitException as soon as the characters of the names of the archive
     *     pass the allowance per entry times the number of allowed entries
     */
    public void countName(String name) {
      nameChars += name.length();
      if (nameChars > maxNameChars) {
        throw new ImportArchiveLimitException(
            "The archive entry names take more than " + maxNameChars + " characters");
      }
    }

    private void transfer(InputStream entry, OutputStream sink) throws IOException {
      entries++;
      checkEntryCount();
      long entryBytes = 0;
      int read;
      while ((read = entry.read(buffer)) != -1) {
        entryBytes += read;
        totalBytes += read;
        if (entryBytes > maxEntryBytes) {
          throw new ImportArchiveLimitException(
              "An archive entry is larger than " + maxEntryBytes + " bytes");
        }
        checkTotalBytes();
        sink.write(buffer, 0, read);
      }
    }

    private void checkEntryCount() {
      checkEntries(entries);
    }

    private void checkTotalBytes() {
      if (totalBytes > maxTotalBytes) {
        throw new ImportArchiveLimitException(
            "The archive expands to more than " + maxTotalBytes + " bytes");
      }
    }
  }
}
