package io.openaev.executors.utils;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

/** Reads the ISO-8601 dates the EDR APIs return. */
@Slf4j
public final class EdrDates {

  private EdrDates() {}

  /** Empty for a missing date, and for an unreadable one, which is logged. */
  public static Optional<Instant> parse(String isoDate) {
    if (isoDate == null || isoDate.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.of(Instant.parse(isoDate));
    } catch (DateTimeParseException e) {
      log.warn("Could not parse the EDR date '{}': {}", isoDate, e.getMessage());
      return Optional.empty();
    }
  }
}
