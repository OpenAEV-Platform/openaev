package io.openaev.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The trigger install guard must not let one failed install disable the detector for every later
 * context of the fork. Under {@code maven.test.failure.ignore} the first context's failure is
 * swallowed by the build, so a guard marked before the install would leave the whole shard running
 * with no trigger and reporting nothing.
 */
@DisplayName("Write-attribution trigger install guard")
class WriteAttrTriggerInstallGuardTest {

  /** Marks the failures these tests force, so the cleanup discards them and nothing else. */
  private static final String FORCED = "forced by the install guard test " + UUID.randomUUID();

  private static final String UNREACHABLE = "database unreachable (" + FORCED + ")";
  private static final String DENIED = "permission denied (" + FORCED + ")";

  /**
   * The failures these tests force are deliberate: once asserted, they leave the JVM-wide list, so
   * the write-attribution gate does not fail the test and the shard report does not count them.
   */
  @AfterEach
  void discardDeliberateFailures() {
    WriteAttrDetectorRecorder.discardInstrumentationFailures(detail -> detail.contains(FORCED));
  }

  @Nested
  @DisplayName("When the first install fails")
  class FirstInstallFails {

    @Test
    @DisplayName("Given a failing first install, should let the next context install")
    void given_failingFirstInstall_should_letTheNextContextInstall() {
      // Arrange
      WriteAttrTriggerInstallGuard guard = new WriteAttrTriggerInstallGuard();
      AtomicInteger secondInstalls = new AtomicInteger();

      // Act
      assertThrows(
          IllegalStateException.class,
          () ->
              guard.installOnce(
                  () -> {
                    throw new IllegalStateException(UNREACHABLE);
                  }));
      guard.installOnce(secondInstalls::incrementAndGet);

      // Assert
      assertEquals(1, secondInstalls.get(), "the install after a failure must run, not be skipped");
      assertTrue(guard.isInstalled());
    }

    @Test
    @DisplayName("Given a failing install, should propagate the failure rather than swallow it")
    void given_failingInstall_should_propagateTheFailure() {
      // Arrange
      WriteAttrTriggerInstallGuard guard = new WriteAttrTriggerInstallGuard();

      // Act
      IllegalStateException thrown =
          assertThrows(
              IllegalStateException.class,
              () ->
                  guard.installOnce(
                      () -> {
                        throw new java.sql.SQLException(DENIED);
                      }));

      // Assert
      assertTrue(thrown.getMessage().contains("cannot install the write-attribution trigger"));
      assertFalse(guard.isInstalled(), "a failed install must not mark the guard");
    }

    @Test
    @DisplayName("Given a failing install, should record an instrumentation failure for the gate")
    void given_failingInstall_should_recordAnInstrumentationFailure() {
      // Arrange
      WriteAttrTriggerInstallGuard guard = new WriteAttrTriggerInstallGuard();
      int before = WriteAttrDetectorRecorder.instrumentationFailures().size();

      // Act
      assertThrows(
          IllegalStateException.class,
          () ->
              guard.installOnce(
                  () -> {
                    throw new java.sql.SQLException(DENIED);
                  }));

      // Assert
      List<String> failures = WriteAttrDetectorRecorder.instrumentationFailures();
      assertEquals(before + 1, failures.size(), "a failed install must reach the shard report");
      assertTrue(failures.get(failures.size() - 1).contains(DENIED));
    }
  }

  @Nested
  @DisplayName("When the first install succeeds")
  class FirstInstallSucceeds {

    @Test
    @DisplayName("Given a successful install, should not install again")
    void given_successfulInstall_should_notInstallAgain() {
      // Arrange
      WriteAttrTriggerInstallGuard guard = new WriteAttrTriggerInstallGuard();
      AtomicInteger installs = new AtomicInteger();

      // Act
      guard.installOnce(installs::incrementAndGet);
      guard.installOnce(installs::incrementAndGet);

      // Assert
      assertEquals(1, installs.get(), "the trigger is installed once per fork");
    }
  }
}
