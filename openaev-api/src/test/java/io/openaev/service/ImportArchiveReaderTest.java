package io.openaev.service;

import static io.openaev.service.ImportArchiveReader.ENTRY_ARRAY_CEILING_BYTES;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.util.unit.DataSize;

/** The reader without Spring: the sizes it is configured with. */
@DisplayName("the import archive reader accepts the sizes an entry array can hold")
class ImportArchiveReaderTest {

  private static final DataSize DEFAULT_ENTRY_SIZE = DataSize.ofMegabytes(20);
  private static final DataSize DEFAULT_TOTAL_SIZE = DataSize.ofMegabytes(100);
  private static final DataSize PAST_THE_ARRAY = DataSize.ofBytes(ENTRY_ARRAY_CEILING_BYTES + 1);
  private static final DataSize AT_THE_ARRAY = DataSize.ofBytes(ENTRY_ARRAY_CEILING_BYTES);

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

  @Nested
  @DisplayName("Configuration")
  class Configuration {

    @ParameterizedTest(name = "entry {0}, total {1}")
    @MethodSource("io.openaev.service.ImportArchiveReaderTest#sizesPastTheArray")
    @DisplayName("an entry and a total size past the largest array are refused at startup")
    void given_entryAndTotalSizePastTheArray_should_refuseTheConfiguration(
        DataSize entrySize, DataSize totalSize) {
      // Act
      Throwable refused = catchThrowable(() -> new ImportArchiveReader(entrySize, totalSize, 10));

      // Assert
      assertInstanceOf(IllegalArgumentException.class, refused);
    }

    @ParameterizedTest(name = "entry {0}, total {1}")
    @MethodSource("io.openaev.service.ImportArchiveReaderTest#sizesAnArrayHolds")
    @DisplayName("the sizes an entry array holds are accepted")
    void given_entrySizeTheArrayHolds_should_acceptTheConfiguration(
        DataSize entrySize, DataSize totalSize) {
      // Act
      Throwable refused = catchThrowable(() -> new ImportArchiveReader(entrySize, totalSize, 10));

      // Assert
      assertNull(refused);
    }
  }
}
