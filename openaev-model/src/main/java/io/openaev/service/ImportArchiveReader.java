package io.openaev.service;

import io.openaev.exception.ImportArchiveLimitException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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
   * @throws IllegalArgumentException when the smaller of the entry size and the total size is past
   *     what the array an entry is read into holds: the application does not start. The sizes also
   *     have to fit the heap.
   */
  public ImportArchiveReader(
      @Value("${" + MAX_ENTRY_SIZE_KEY + ":20MB}") DataSize maxEntrySize,
      @Value("${" + MAX_TOTAL_SIZE_KEY + ":100MB}") DataSize maxTotalSize,
      @Value("${" + MAX_ENTRIES_KEY + ":10000}") int maxEntries) {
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
    this.maxArchiveBytes =
        maxTotalBytes + maxEntries * HEADER_BYTES_PER_ENTRY + ARCHIVE_OVERHEAD_BYTES;
    this.maxNameChars = maxEntries * HEADER_BYTES_PER_ENTRY;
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

  /** Creates the empty file the archive is staged in. */
  public File createStaging(String prefix) throws IOException {
    return File.createTempFile(prefix, ".zip");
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
    ZipFile zip = new ZipFile(staging);
    try {
      checkEntries(zip.size());
    } catch (ImportArchiveLimitException refused) {
      zip.close();
      throw refused;
    }
    return zip;
  }

  private void checkEntries(long entries) {
    if (entries > maxEntries) {
      throw new ImportArchiveLimitException(
          "The archive holds more than " + maxEntries + " entries");
    }
  }

  public Budget newBudget() {
    return new Budget();
  }

  /** What one archive has read so far. */
  public final class Budget {

    private final byte[] buffer = new byte[BUFFER_SIZE];
    private long totalBytes;
    private int entries;
    private long nameChars;

    private Budget() {}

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

    /** A budget of its own, for entries that are read again on this one or counted into it. */
    public Budget probe() {
      return new Budget();
    }

    /**
     * Counts what {@code probe} read, for entries that nothing else reads.
     *
     * @throws ImportArchiveLimitException when the entries or the bytes pass their limit
     */
    public void absorb(Budget probe) {
      entries += probe.entries;
      totalBytes += probe.totalBytes;
      checkEntryCount();
      checkTotalBytes();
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
