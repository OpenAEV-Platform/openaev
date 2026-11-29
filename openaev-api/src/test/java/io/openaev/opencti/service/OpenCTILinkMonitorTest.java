package io.openaev.opencti.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("OpenCTI link monitor")
class OpenCTILinkMonitorTest {

  private final OpenCTILinkMonitor monitor = new OpenCTILinkMonitor();

  @Test
  @DisplayName("given no call should report none")
  void given_noCall_should_reportNone() {
    assertThat(monitor.lastCall("tenant-a")).isEmpty();
  }

  @Test
  @DisplayName("given a failure then a success should keep the last call per tenant")
  void given_failureThenSuccess_should_keepTheLastCallPerTenant() {
    monitor.failure("tenant-a", "connection refused");
    monitor.failure("tenant-b", "HTTP 401");
    monitor.success("tenant-a");

    assertThat(monitor.lastCall("tenant-a"))
        .hasValueSatisfying(
            c -> {
              assertThat(c.success()).isTrue();
              assertThat(c.error()).isNull();
            });
    assertThat(monitor.lastCall("tenant-b"))
        .hasValueSatisfying(
            c -> {
              assertThat(c.success()).isFalse();
              assertThat(c.error()).isEqualTo("HTTP 401");
            });
  }

  @Test
  @DisplayName("given a long error should truncate it")
  void given_longError_should_truncateIt() {
    monitor.failure("tenant-a", "x".repeat(1000));

    assertThat(monitor.lastCall("tenant-a").orElseThrow().error())
        .hasSize(OpenCTILinkMonitor.MAX_ERROR_LENGTH)
        .endsWith("...");
  }

  @Test
  @DisplayName("given no tenant should record nothing")
  void given_noTenant_should_recordNothing() {
    monitor.failure(null, "boom");
    monitor.success(null);

    assertThat(monitor.lastCall(null)).isEmpty();
  }
}
