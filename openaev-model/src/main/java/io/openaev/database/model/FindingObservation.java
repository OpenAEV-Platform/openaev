package io.openaev.database.model;

/**
 * How a detection was made.
 *
 * <ul>
 *   <li>{@link #ACTIVE}: the inject itself observed it when it ran (a scanner, an agent).
 *   <li>{@link #PASSIVE}: a third-party source returned what it observed earlier (Shodan, Censys):
 *       the inject date is the time of the lookup, not of the observation.
 * </ul>
 *
 * A finding is {@link #ACTIVE} as soon as one of its occurrences is.
 */
public enum FindingObservation {
  ACTIVE,
  PASSIVE;

  /** The observation an output names ({@code active} or {@code passive}), active otherwise. */
  public static FindingObservation fromOutput(String value) {
    return value != null && PASSIVE.name().equalsIgnoreCase(value.strip()) ? PASSIVE : ACTIVE;
  }
}
