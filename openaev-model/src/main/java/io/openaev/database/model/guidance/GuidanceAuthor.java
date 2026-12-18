package io.openaev.database.model.guidance;

/**
 * Who wrote a remediation or a mitigation: a person, the AI or a collector. Stored in the database
 * type guidance_author_enum. Whether the text still fits its action is kept apart, in an outdated
 * flag.
 */
public enum GuidanceAuthor {
  HUMAN,
  AI,
  COLLECTOR
}
