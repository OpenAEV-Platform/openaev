package io.openaev.executors.edr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.executors.model.AgentRegisterInput;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class EdrGroupTest {

  private static final EdrDevice DEVICE = new EdrDevice(new AgentRegisterInput(), Set.of());

  @Test
  @DisplayName("Keeps the devices of the other groups when one group fails")
  void given_oneFailingGroup_should_keepTheOthers() {
    // Arrange
    Function<String, List<EdrDevice>> readGroup = groupId -> failOn("b", groupId);

    // Act
    List<EdrDevice> devices = EdrGroup.readDevices(List.of("a", "b", "c"), readGroup);

    // Assert
    assertThat(devices).hasSize(2);
  }

  @Test
  @DisplayName("Fails when every group fails, so no heartbeat says the connector is fine")
  void given_everyGroupFailing_should_throw() {
    // Arrange
    Function<String, List<EdrDevice>> readGroup = groupId -> failOn(groupId, groupId);

    // Act & Assert
    assertThatThrownBy(() -> EdrGroup.readDevices(List.of("a", "b"), readGroup))
        .isInstanceOf(IllegalStateException.class);
  }

  private static List<EdrDevice> failOn(String failingGroupId, String groupId) {
    if (groupId.equals(failingGroupId)) {
      throw new IllegalStateException("group " + groupId + " unreachable");
    }
    return List.of(DEVICE);
  }
}
