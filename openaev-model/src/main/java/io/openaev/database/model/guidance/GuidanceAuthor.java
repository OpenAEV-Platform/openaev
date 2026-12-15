package io.openaev.database.model.guidance;

/**
 * Who wrote a remediation or a mitigation, or that it needs a check. Stored in the database type
 * guidance_author_enum.
 */
public enum GuidanceAuthor {
  HUMAN,
  AI,
  // Written, by a human or by AI, for an earlier version of the action: it needs a human check.
  OUTDATED
}
