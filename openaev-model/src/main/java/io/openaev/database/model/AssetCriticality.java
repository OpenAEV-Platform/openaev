package io.openaev.database.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * Business criticality of an {@link Asset}, used to prioritize exposure and risk - a cross-cutting
 * concept shared by every exposure-management platform (Microsoft Very High/High/Medium/Low,
 * Axonius, Tenable, ...).
 */
@Getter
@RequiredArgsConstructor
public enum AssetCriticality {
  VERY_HIGH(4),
  HIGH(3),
  MEDIUM(2),
  LOW(1),
  UNKNOWN(1);

  /**
   * How much each finding on an asset of this criticality weighs in its Attack Path chokepoint
   * score. An asset with no criticality weighs as {@link #LOW}, never zero, so it is still ranked.
   */
  private final int chokepointWeight;

  /**
   * The chokepoint weight of a criticality by name; none, or a name it does not know, weighs LOW.
   */
  public static int chokepointWeightOf(String criticality) {
    for (AssetCriticality value : values()) {
      if (value.name().equals(criticality)) {
        return value.chokepointWeight;
      }
    }
    return LOW.chokepointWeight;
  }
}
