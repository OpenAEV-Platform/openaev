package io.openaev.database.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.openaev.exception.ProtectedEntityException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * An entity the platform protects: shown as a Danger Zone in the UI, and refused some actions
 * (always deletion) whoever asks. Each implementer keeps its own column and API field; this only
 * shares the check and its message.
 */
public interface Protectable {

  /** Whether the entity is protected. */
  @JsonIgnore
  boolean isProtectedEntity();

  /** What the entity is, as the start of a sentence, e.g. "The administrators group". */
  @JsonIgnore
  String protectedEntityLabel();

  /**
   * Refuses {@code action} on a protected entity, with a bad request: "{label} is protected (Danger
   * Zone) and cannot be {action}".
   *
   * @param entity the entity the action targets
   * @param action the past participle of the action, e.g. "deleted"
   */
  static void assertNotProtected(@NotNull Protectable entity, @NotBlank String action) {
    if (entity.isProtectedEntity()) {
      throw new ProtectedEntityException(
          entity.protectedEntityLabel() + " is protected (Danger Zone) and cannot be " + action);
    }
  }
}
