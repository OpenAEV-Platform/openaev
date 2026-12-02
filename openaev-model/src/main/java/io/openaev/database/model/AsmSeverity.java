package io.openaev.database.model;

/**
 * Severity of an {@link AsmFinding}, the common five-level scale used by ASM/vulnerability
 * scanners. INFO carries no exploitability on its own (e.g. a disclosed banner) and ranks below
 * LOW.
 */
public enum AsmSeverity {
  INFO,
  LOW,
  MEDIUM,
  HIGH,
  CRITICAL;
}
