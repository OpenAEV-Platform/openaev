package io.openaev.service.payload;

import io.openaev.database.model.Payload;
import io.openaev.rest.exception.BadRequestException;
import java.util.Arrays;
import java.util.Optional;

/**
 * What a customized copy may change on its Filigran version: its command, arguments and platforms.
 */
public enum CustomizableField {
  COMMAND_EXECUTOR("command_executor"),
  COMMAND_CONTENT("command_content"),
  CLEANUP_EXECUTOR("payload_cleanup_executor"),
  CLEANUP_COMMAND("payload_cleanup_command"),
  PLATFORMS("payload_platforms"),
  ARGUMENTS("payload_arguments"),
  PREREQUISITES("payload_prerequisites");

  public static final String LOCKED_ON_CUSTOMIZED_COPY =
      "A customized copy only changes its commands, arguments, prerequisites and platforms";

  private final String key;

  CustomizableField(String key) {
    this.key = key;
  }

  public static Optional<CustomizableField> ofKey(String key) {
    return Arrays.stream(values()).filter(field -> field.key.equals(key)).findFirst();
  }

  /** A customized copy takes everything else from its Filigran version. */
  public static void refuseLockedChanges(Payload current, PayloadChange change) {
    if (current.isCustomized() && change.keys().stream().anyMatch(key -> ofKey(key).isEmpty())) {
      throw new BadRequestException(LOCKED_ON_CUSTOMIZED_COPY);
    }
  }
}
