package io.openaev.service;

import io.openaev.exception.ImportArchiveLimitException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipFile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

/**
 * Reads the entries of an uploaded import archive within the configured limits: the bytes of one
 * entry, the bytes of all entries of the archive, and the number of entries. An archive file opened
 * whole is also bounded in size: the total bytes, plus a fixed allowance per allowed entry and per
 * archive. Where an import holds the entry names of an archive read as a stream, their characters
 * add up to at most that allowance per entry times the number of allowed entries.
 */
@Component
public class ImportArchiveReader {

  public static final String MAX_ENTRY_SIZE_KEY = "openaev.import.archive.max-entry-size";
  public static final String MAX_TOTAL_SIZE_KEY = "openaev.import.archive.max-total-size";
  public static final String MAX_ENTRIES_KEY = "openaev.import.archive.max-entries";

  private static final int BUFFER_SIZE = 8192;
  // Room the archive file may take beyond the expanded content: entry headers, its end record and
  // comment, and what compression adds to content it cannot shrink.
  public static final long HEADER_BYTES_PER_ENTRY = 1024;
  public static final long ARCHIVE_OVERHEAD_BYTES = 1024 * 1024;

  private final long maxEntryBytes;
  private final long maxTotalBytes;
  private final int maxEntries;
  private final long maxArchiveBytes;
  private final long maxNameChars;

  public ImportArchiveReader(
      @Value("${" + MAX_ENTRY_SIZE_KEY + ":20MB}") DataSize maxEntrySize,
      @Value("${" + MAX_TOTAL_SIZE_KEY + ":100MB}") DataSize maxTotalSize,
      @Value("${" + MAX_ENTRIES_KEY + ":10000}") int maxEntries) {
    this.maxEntryBytes = maxEntrySize.toBytes();
    this.maxTotalBytes = maxTotalSize.toBytes();
    this.maxEntries = maxEntries;
    this.maxArchiveBytes =
        maxTotalBytes + maxEntries * HEADER_BYTES_PER_ENTRY + ARCHIVE_OVERHEAD_BYTES;
    this.maxNameChars = maxEntries * HEADER_BYTES_PER_ENTRY;
  }

  /**
   * Opens an archive file whose size is within what the limits allow. Opening it reads its whole
   * central directory into memory, before any entry is read.
   *
   * @throws ImportArchiveLimitException when the file is larger, before it is opened
   */
  public ZipFile openArchive(File archive) throws IOException {
    if (archive.length() > maxArchiveBytes) {
      throw new ImportArchiveLimitException(
          "The archive file is larger than " + maxArchiveBytes + " bytes");
    }
    return new ZipFile(archive);
  }

  /** Starts the read of one archive: its total size and its entry count start from zero. */
  public Budget newBudget() {
    return new Budget();
  }

  /** What one archive has read so far. */
  public final class Budget {

    private long totalBytes;
    private int entries;
    private long nameChars;

    private Budget() {}

    /**
     * Reads one entry to its end.
     *
     * @throws ImportArchiveLimitException as soon as the entry, the archive or the entry count
     *     passes its limit; the rest of the entry is not read
     */
    public byte[] readEntry(InputStream entry) throws IOException {
      ByteArrayOutputStream content = new ByteArrayOutputStream();
      transfer(entry, content);
      return content.toByteArray();
    }

    /**
     * Reads one entry to its end and drops its content. Moving past an entry expands it as much as
     * reading it, so it counts against the same limits.
     *
     * @throws ImportArchiveLimitException as soon as the entry, the archive or the entry count
     *     passes its limit
     */
    public void skipEntry(InputStream entry) throws IOException {
      transfer(entry, OutputStream.nullOutputStream());
    }

    /**
     * Counts the name of an entry of an archive read as a stream, where no file size check bounds
     * the names.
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
      if (entries > maxEntries) {
        throw new ImportArchiveLimitException(
            "The archive holds more than " + maxEntries + " entries");
      }
      byte[] buffer = new byte[BUFFER_SIZE];
      long entryBytes = 0;
      int read;
      while ((read = entry.read(buffer)) != -1) {
        entryBytes += read;
        totalBytes += read;
        if (entryBytes > maxEntryBytes) {
          throw new ImportArchiveLimitException(
              "An archive entry is larger than " + maxEntryBytes + " bytes");
        }
        if (totalBytes > maxTotalBytes) {
          throw new ImportArchiveLimitException(
              "The archive expands to more than " + maxTotalBytes + " bytes");
        }
        sink.write(buffer, 0, read);
      }
    }
  }
}
