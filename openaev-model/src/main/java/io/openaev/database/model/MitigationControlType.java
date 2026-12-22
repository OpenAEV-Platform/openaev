package io.openaev.database.model;

/** What a mitigation does against an action that was not prevented. */
public enum MitigationControlType {
  /** Sees the action happen, e.g. a SIEM rule. */
  DETECTION,
  /** Blocks the action, e.g. an EDR policy. */
  PREVENTION,
  /** Removes the weakness the action uses, e.g. a configuration change. */
  HARDENING
}
