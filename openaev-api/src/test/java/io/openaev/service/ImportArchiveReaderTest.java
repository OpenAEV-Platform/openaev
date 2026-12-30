package io.openaev.service;

import static io.openaev.service.ImportArchiveReader.ARCHIVE_OVERHEAD_BYTES;
import static io.openaev.service.ImportArchiveReader.ENTRY_ARRAY_CEILING_BYTES;
import static io.openaev.service.ImportArchiveReader.HEADER_BYTES_PER_ENTRY;
import static io.openaev.service.ImportArchiveReader.MAX_ENTRIES_KEY;
import static io.openaev.service.ImportArchiveReader.MAX_ENTRY_SIZE_KEY;
import static io.openaev.service.ImportArchiveReader.MAX_TOTAL_SIZE_KEY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import io.openaev.exception.ImportArchiveLimitException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.unit.DataSize;

/** The reader without Spring: its configured sizes, how it opens an archive, its budgets. */
@DisplayName("the import archive reader checks its sizes, the archive it opens and its budgets")
class ImportArchiveReaderTest {

  private static final DataSize DEFAULT_ENTRY_SIZE = DataSize.ofMegabytes(20);
  private static final DataSize DEFAULT_TOTAL_SIZE = DataSize.ofMegabytes(100);
  private static final DataSize PAST_THE_ARRAY = DataSize.ofBytes(ENTRY_ARRAY_CEILING_BYTES + 1);
  private static final DataSize AT_THE_ARRAY = DataSize.ofBytes(ENTRY_ARRAY_CEILING_BYTES);

  private static final int ENTRIES = 10;
  private static final DataSize LIMIT_BYTES = DataSize.ofBytes(100);
  // What the archive file ceiling adds to the total size.
  private static final long CEILING_ALLOWANCE =
      ENTRIES * HEADER_BYTES_PER_ENTRY + ARCHIVE_OVERHEAD_BYTES;

  // Each fills the room a budget at 90 of 100 bytes has left.
  private static final byte[] FIRST_CONTENT = "first-read".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] SECOND_CONTENT = "other-read".getBytes(StandardCharsets.US_ASCII);

  private static Stream<Arguments> totalSizesThatCannotBeAdded() {
    return Stream.of(
        Arguments.of(DataSize.ofBytes(Long.MAX_VALUE)),
        Arguments.of(DataSize.ofBytes(Long.MAX_VALUE - CEILING_ALLOWANCE + 1)));
  }

  private static Stream<Arguments> sizesPastTheArray() {
    return Stream.of(
        Arguments.of(PAST_THE_ARRAY, PAST_THE_ARRAY),
        Arguments.of(PAST_THE_ARRAY, DataSize.ofGigabytes(8)),
        Arguments.of(DataSize.ofGigabytes(8), PAST_THE_ARRAY));
  }

  private static Stream<Arguments> sizesAnArrayHolds() {
    return Stream.of(
        Arguments.of(DEFAULT_ENTRY_SIZE, DEFAULT_TOTAL_SIZE),
        Arguments.of(AT_THE_ARRAY, AT_THE_ARRAY),
        Arguments.of(PAST_THE_ARRAY, AT_THE_ARRAY),
        Arguments.of(AT_THE_ARRAY, PAST_THE_ARRAY));
  }

  /** One setting at a value that is not positive, the others at their defaults. */
  private static Stream<Arguments> nonPositiveLimits() {
    return Stream.of(0L, -1L)
        .flatMap(
            value ->
                Stream.of(
                    Arguments.of(MAX_ENTRY_SIZE_KEY, value),
                    Arguments.of(MAX_TOTAL_SIZE_KEY, value),
                    Arguments.of(MAX_ENTRIES_KEY, value)));
  }

  private static ImportArchiveReader readerWith(String setting, long value) {
    return new ImportArchiveReader(
        MAX_ENTRY_SIZE_KEY.equals(setting) ? DataSize.ofBytes(value) : DEFAULT_ENTRY_SIZE,
        MAX_TOTAL_SIZE_KEY.equals(setting) ? DataSize.ofBytes(value) : DEFAULT_TOTAL_SIZE,
        MAX_ENTRIES_KEY.equals(setting) ? Math.toIntExact(value) : ENTRIES);
  }

  // Nine entries of ten allowed, then two more; 90 bytes of 100 allowed, then 5 and 10 more.
  private static Stream<Arguments> readsPastTheCombinedLimit() {
    return Stream.of(
        Arguments.of(new int[] {0, 0, 0, 0, 0, 0, 0, 0, 0}, new int[] {0, 0}),
        Arguments.of(new int[] {90}, new int[] {5, 10}));
  }

  private static ByteArrayInputStream entryOf(int bytes) {
    return new ByteArrayInputStream(new byte[bytes]);
  }

  private static byte[] zipOfEntries(int count) throws IOException {
    ByteArrayOutputStream archive = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(archive)) {
      for (int index = 0; index < count; index++) {
        zip.putNextEntry(new ZipEntry("entry-" + index + ".bin"));
        zip.write(1);
        zip.closeEntry();
      }
    }
    return archive.toByteArray();
  }

  /**
   * An archive file that counts how many times its entries are listed, and tells whether it is
   * closed; closing it fails when {@code failsToClose}.
   */
  private static final class ListingCountingZipFile extends ZipFile {

    private final AtomicInteger listings = new AtomicInteger();
    private final boolean failsToClose;
    private boolean closed;

    ListingCountingZipFile(File file, boolean failsToClose) throws IOException {
      super(file);
      this.failsToClose = failsToClose;
    }

    @Override
    public Enumeration<? extends ZipEntry> entries() {
      listings.incrementAndGet();
      return super.entries();
    }

    @Override
    public Stream<? extends ZipEntry> stream() {
      listings.incrementAndGet();
      return super.stream();
    }

    @Override
    public void close() throws IOException {
      closed = true;
      super.close();
      if (failsToClose) {
        throw new IOException("The archive failed to close");
      }
    }
  }

  @Nested
  @DisplayName("Configuration")
  class Configuration {

    @ParameterizedTest(name = "{0} = {1}")
    @MethodSource("io.openaev.service.ImportArchiveReaderTest#nonPositiveLimits")
    @DisplayName("an entry size, a total size or an entry count that is not positive is refused")
    void given_limitThatIsNotPositive_should_refuseTheConfigurationNamingIt(
        String setting, long value) {
      // Act
      Throwable refused = catchThrowable(() -> readerWith(setting, value));

      // Assert
      assertInstanceOf(IllegalArgumentException.class, refused);
      assertThat(refused).hasMessageContaining(setting);
    }

    @Test
    @DisplayName("the smallest positive entry size, total size and entry count are accepted")
    void given_smallestPositiveLimits_should_acceptTheConfiguration() {
      // Act
      Throwable refused =
          catchThrowable(
              () -> new ImportArchiveReader(DataSize.ofBytes(1), DataSize.ofBytes(1), 1));

      // Assert
      assertNull(refused);
    }

    @ParameterizedTest(name = "entry {0}, total {1}")
    @MethodSource("io.openaev.service.ImportArchiveReaderTest#sizesPastTheArray")
    @DisplayName("an entry and a total size past the largest array are refused at startup")
    void given_entryAndTotalSizePastTheArray_should_refuseTheConfiguration(
        DataSize entrySize, DataSize totalSize) {
      // Act
      Throwable refused =
          catchThrowable(() -> new ImportArchiveReader(entrySize, totalSize, ENTRIES));

      // Assert
      assertInstanceOf(IllegalArgumentException.class, refused);
    }

    @ParameterizedTest(name = "entry {0}, total {1}")
    @MethodSource("io.openaev.service.ImportArchiveReaderTest#sizesAnArrayHolds")
    @DisplayName("the sizes an entry array holds are accepted")
    void given_entrySizeTheArrayHolds_should_acceptTheConfiguration(
        DataSize entrySize, DataSize totalSize) {
      // Act
      Throwable refused =
          catchThrowable(() -> new ImportArchiveReader(entrySize, totalSize, ENTRIES));

      // Assert
      assertNull(refused);
    }

    @ParameterizedTest(name = "total {0}")
    @MethodSource("io.openaev.service.ImportArchiveReaderTest#totalSizesThatCannotBeAdded")
    @DisplayName("a total size the archive file ceiling cannot be added to is refused at startup")
    void given_totalSizeThatCannotBeAddedToTheCeiling_should_refuseTheConfiguration(
        DataSize totalSize) {
      // Act
      Throwable refused =
          catchThrowable(() -> new ImportArchiveReader(DEFAULT_ENTRY_SIZE, totalSize, ENTRIES));

      // Assert
      assertInstanceOf(IllegalArgumentException.class, refused);
      assertThat(refused).hasMessageContaining(MAX_TOTAL_SIZE_KEY);
    }

    @Test
    @DisplayName(
        "the largest total size the archive file ceiling can be added to keeps its ceiling")
    void given_largestTotalSizeThatCanBeAdded_should_keepTheCeilingExact() {
      // Arrange
      long ceiling = Long.MAX_VALUE - 5;
      DataSize totalSize = DataSize.ofBytes(ceiling - CEILING_ALLOWANCE);
      ImportArchiveReader reader = new ImportArchiveReader(DEFAULT_ENTRY_SIZE, totalSize, ENTRIES);

      // Act
      Throwable atTheCeiling = catchThrowable(() -> reader.checkArchiveSize(ceiling));
      Throwable pastTheCeiling = catchThrowable(() -> reader.checkArchiveSize(ceiling + 1));

      // Assert
      assertNull(atTheCeiling);
      assertInstanceOf(ImportArchiveLimitException.class, pastTheCeiling);
    }
  }

  @Nested
  @DisplayName("Opening")
  class Opening {

    @TempDir private Path stagingDirectory;

    @Test
    @DisplayName("only the owner of the staging file reads and writes it")
    void given_newStagingFile_should_giveAccessToItsOwnerOnly() throws IOException {
      // Arrange
      ImportArchiveReader reader = new ImportArchiveReader(LIMIT_BYTES, LIMIT_BYTES, ENTRIES);

      // Act
      Path staging = reader.createStaging("staging-").toPath();

      // Assert
      try {
        assertEquals(
            PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(staging));
      } finally {
        Files.delete(staging);
      }
    }

    @ParameterizedTest(name = "closing fails: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("an archive past the entry count is refused before its entries are listed")
    void given_archiveWithMoreEntriesThanTheLimit_should_refuseItBeforeListingTheEntries(
        boolean closingFails) throws IOException {
      // Arrange
      ImportArchiveReader reader = spy(new ImportArchiveReader(LIMIT_BYTES, LIMIT_BYTES, ENTRIES));
      File staging = stagingDirectory.resolve("staged.zip").toFile();
      List<ListingCountingZipFile> opened = new ArrayList<>();
      doAnswer(
              open -> {
                ListingCountingZipFile zip =
                    new ListingCountingZipFile(open.getArgument(0), closingFails);
                opened.add(zip);
                return zip;
              })
          .when(reader)
          .openStaged(staging);
      InputStream archive = new ByteArrayInputStream(zipOfEntries(ENTRIES + 1));

      // Act
      Throwable refused = catchThrowable(() -> reader.openArchive(archive, staging));

      // Assert
      assertInstanceOf(ImportArchiveLimitException.class, refused);
      assertEquals(1, opened.size());
      assertEquals(0, opened.getFirst().listings.get());
      assertTrue(opened.getFirst().closed);
      assertEquals(closingFails ? 1 : 0, refused.getSuppressed().length);
    }
  }

  @Nested
  @DisplayName("Entry count")
  class EntryCount {

    @Test
    @DisplayName("at the largest entry count accepted, the last entry is read and the next refused")
    void given_oneEntryBelowTheLargestCount_should_readTheLastEntryAndRefuseTheNext() {
      // Arrange
      ImportArchiveReader reader =
          new ImportArchiveReader(LIMIT_BYTES, LIMIT_BYTES, Integer.MAX_VALUE);
      ImportArchiveReader.Budget budget = reader.newBudget(Integer.MAX_VALUE - 1L);
      InputStream empty = InputStream.nullInputStream();

      // Act
      Throwable last = catchThrowable(() -> budget.skipEntry(empty));
      Throwable next = catchThrowable(() -> budget.skipEntry(empty));

      // Assert
      assertNull(last);
      assertInstanceOf(ImportArchiveLimitException.class, next);
    }
  }

  @Nested
  @DisplayName("Probe")
  class Probe {

    @ParameterizedTest(name = "parent {0}, probe {1}")
    @MethodSource("io.openaev.service.ImportArchiveReaderTest#readsPastTheCombinedLimit")
    @DisplayName("a probe of a budget that used most of a limit stops at the limit of both")
    void given_probeOfBudgetNearALimit_should_stopAtTheCombinedLimit(int[] parent, int[] probeReads)
        throws IOException {
      // Arrange
      ImportArchiveReader reader = new ImportArchiveReader(LIMIT_BYTES, LIMIT_BYTES, ENTRIES);
      ImportArchiveReader.Budget budget = reader.newBudget();
      for (int bytes : parent) {
        budget.skipEntry(entryOf(bytes));
      }
      ImportArchiveReader.Budget probe = budget.probe();
      for (int i = 0; i < probeReads.length - 1; i++) {
        probe.skipEntry(entryOf(probeReads[i]));
      }

      // Act
      Throwable refused =
          catchThrowable(() -> probe.skipEntry(entryOf(probeReads[probeReads.length - 1])));

      // Assert
      assertInstanceOf(ImportArchiveLimitException.class, refused);
    }

    @Test
    @DisplayName("two probes of one budget each start from the budget and read their own content")
    void given_twoProbesOfOneBudget_should_countAndReadEachOnItsOwn() throws IOException {
      // Arrange
      ImportArchiveReader reader = new ImportArchiveReader(LIMIT_BYTES, LIMIT_BYTES, ENTRIES);
      ImportArchiveReader.Budget budget = reader.newBudget();
      budget.skipEntry(entryOf(90));
      ImportArchiveReader.Budget first = budget.probe();
      byte[] firstRead = first.readEntry(new ByteArrayInputStream(FIRST_CONTENT));
      ImportArchiveReader.Budget second = budget.probe();
      byte[][] secondRead = new byte[1][];

      // Act
      Throwable refused =
          catchThrowable(
              () -> secondRead[0] = second.readEntry(new ByteArrayInputStream(SECOND_CONTENT)));

      // Assert
      assertNull(refused);
      assertArrayEquals(FIRST_CONTENT, firstRead);
      assertArrayEquals(SECOND_CONTENT, secondRead[0]);
    }

    @Test
    @DisplayName("what a probe read within the room left is counted into the budget it came from")
    void given_probeWithinTheRoomLeft_should_countWhatItReadIntoTheBudget() throws IOException {
      // Arrange
      ImportArchiveReader reader = new ImportArchiveReader(LIMIT_BYTES, LIMIT_BYTES, ENTRIES);
      ImportArchiveReader.Budget budget = reader.newBudget();
      budget.skipEntry(entryOf(90));
      ImportArchiveReader.Budget probe = budget.probe();
      probe.skipEntry(entryOf(5));
      budget.absorb(probe);
      budget.skipEntry(entryOf(5));

      // Act
      Throwable refused = catchThrowable(() -> budget.skipEntry(entryOf(1)));

      // Assert
      assertInstanceOf(ImportArchiveLimitException.class, refused);
    }
  }
}
