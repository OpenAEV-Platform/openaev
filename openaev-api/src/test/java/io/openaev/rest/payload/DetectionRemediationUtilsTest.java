package io.openaev.rest.payload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Command;
import io.openaev.database.model.DetectionRemediation;
import io.openaev.database.model.Payload;
import io.openaev.database.model.SecurityPlatform;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.SecurityPlatformRepository;
import io.openaev.rest.payload.form.DetectionRemediationInput;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A detection remediation takes a sent id only when it belongs to the payload written")
class DetectionRemediationUtilsTest {

  private static final String TENANT = "tenant-id";

  private final SecurityPlatformRepository platforms = mock(SecurityPlatformRepository.class);
  private final DetectionRemediationUtils utils = new DetectionRemediationUtils(platforms);

  DetectionRemediationUtilsTest() {
    when(platforms.findByIdAndTenantId(eq("platform-id"), eq(TENANT)))
        .thenReturn(Optional.of(new SecurityPlatform()));
  }

  private static Payload payload(DetectionRemediation... remediations) {
    Payload payload = new Command();
    payload.setTenant(new Tenant(TENANT));
    payload.setDetectionRemediations(List.of(remediations));
    return payload;
  }

  private static DetectionRemediation remediation(String id, String values) {
    DetectionRemediation remediation = new DetectionRemediation();
    remediation.setId(id);
    remediation.setValues(values);
    return remediation;
  }

  private static DetectionRemediationInput input(String id, String values) {
    DetectionRemediationInput input = new DetectionRemediationInput();
    input.setId(id);
    input.setSecurityPlatformId("platform-id");
    input.setValues(values);
    return input;
  }

  @Test
  @DisplayName(
      "given an id of a current remediation when copying with ids then the id is carried over")
  void given_idOfCurrentRemediation_should_carryOverTheId() {
    Payload target = payload(remediation("own-id", "own"));

    utils.copy(List.of(input("own-id", "new")), target, true);

    assertThat(target.getDetectionRemediations())
        .singleElement()
        .satisfies(
            copy -> {
              assertThat(copy.getId()).isEqualTo("own-id");
              assertThat(copy.getValues()).isEqualTo("new");
            });
  }

  @Test
  @DisplayName(
      "given an id of a remediation of another payload when copying with ids then the id is dropped")
  void given_idOfRemediationOfOtherPayload_should_createNewRemediation() {
    Payload other = payload(remediation("other-id", "other"));
    Payload target = payload(remediation("own-id", "own"));

    utils.copy(List.of(input("other-id", "new")), target, true);

    assertThat(target.getDetectionRemediations())
        .singleElement()
        .satisfies(copy -> assertThat(copy.getId()).isNull());
    assertThat(other.getDetectionRemediations())
        .singleElement()
        .satisfies(
            untouched -> {
              assertThat(untouched.getId()).isEqualTo("other-id");
              assertThat(untouched.getValues()).isEqualTo("other");
              assertThat(untouched.getPayload()).isSameAs(other);
            });
  }

  @Test
  @DisplayName("given an unknown id when copying with ids then the id is dropped")
  void given_unknownId_should_createNewRemediation() {
    Payload target = payload(remediation("own-id", "own"));

    utils.copy(List.of(input("unknown-id", "new")), target, true);

    assertThat(target.getDetectionRemediations())
        .singleElement()
        .satisfies(copy -> assertThat(copy.getId()).isNull());
  }

  @Test
  @DisplayName("given no id when copying with ids then a new remediation is created")
  void given_noId_should_createNewRemediation() {
    Payload target = payload();

    utils.copy(List.of(input(null, "new")), target, true);

    assertThat(target.getDetectionRemediations())
        .singleElement()
        .satisfies(copy -> assertThat(copy.getId()).isNull());
  }

  @Test
  @DisplayName(
      "given the id of a current remediation twice when copying with ids then it is carried over once")
  void given_sameCurrentIdTwice_should_carryItOverOnce() {
    Payload target = payload(remediation("own-id", "own"));

    utils.copy(List.of(input("own-id", "first"), input("own-id", "second")), target, true);

    assertThat(target.getDetectionRemediations()).hasSize(2);
    assertThat(target.getDetectionRemediations()).filteredOn(r -> r.getId() != null).hasSize(1);
  }

  @Test
  @DisplayName(
      "given an id of a current remediation when copying without ids then the id is dropped")
  void given_copyWithoutIds_should_dropEveryId() {
    Payload target = payload(remediation("own-id", "own"));

    utils.copy(List.of(input("own-id", "new")), target, false);

    assertThat(target.getDetectionRemediations())
        .singleElement()
        .satisfies(copy -> assertThat(copy.getId()).isNull());
  }

  @Test
  @DisplayName(
      "given remediations of another payload when copying them with ids then the ids are dropped")
  void given_remediationEntitiesOfOtherPayload_should_dropTheirIds() {
    Payload target = payload();
    SecurityPlatform platform = new SecurityPlatform();
    DetectionRemediation origin = remediation("other-id", "other");
    origin.setSecurityPlatform(platform);

    utils.copy(List.of(origin), target, true);

    assertThat(target.getDetectionRemediations())
        .singleElement()
        .satisfies(copy -> assertThat(copy.getId()).isNull());
  }
}
