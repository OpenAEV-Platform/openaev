package io.openaev.database.model.guidance;

/** Who wrote a remediation or a mitigation. Stored in the database type author_enum. */
public enum GuidanceAuthor {
  HUMAN,
  AI,
  // Written by AI for an earlier state of the action, so it needs a human check.
  AI_OUTDATED
}
