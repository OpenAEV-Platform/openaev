package io.openaev.executors.edr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;

/**
 * A group of devices in the EDR, saved as an asset group.
 *
 * @param description {@code null} keeps the description the asset group already has
 */
@Slf4j
public record EdrGroup(String id, String name, String description) {

  /** The group ids set in the connector, as {@code "a, b, a"}: {@code [a, b]}, empty if none. */
  public static List<String> parseIds(String setting) {
    if (setting == null) {
      return List.of();
    }
    return Stream.of(setting.split(","))
        .map(String::trim)
        .filter(id -> !id.isBlank())
        .distinct()
        .toList();
  }

  /** The devices of every group. A group that fails is skipped, unless all of them fail. */
  public static List<EdrDevice> readDevices(
      Collection<String> groupIds, Function<String, List<EdrDevice>> readGroup) {
    List<EdrDevice> devices = new ArrayList<>();
    RuntimeException lastFailure = null;
    boolean oneGroupRead = false;
    for (String groupId : groupIds) {
      try {
        devices.addAll(readGroup.apply(groupId));
        oneGroupRead = true;
      } catch (RuntimeException e) {
        log.error("Skipping device group {}: {}", groupId, e.getMessage(), e);
        lastFailure = e;
      }
    }
    if (!oneGroupRead && lastFailure != null) {
      throw lastFailure;
    }
    return devices;
  }
}
