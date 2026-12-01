package io.openaev.database.model;

/**
 * Severity of an {@link AsmFinding}, the common four-level scale used by ASM/vulnerability
 * scanners.
 */
public enum SeverityEnum {
  LOW,
  MEDIUM,
  HIGH,
  CRITICAL;
}
