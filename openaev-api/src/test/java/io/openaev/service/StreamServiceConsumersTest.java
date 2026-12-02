package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.database.model.Tenant;
import io.openaev.service.attackpath.AttackPathAccessControl;
import io.openaev.service.stream.StreamClearanceService;
import io.openaev.service.stream.StreamVisibilityService;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.Disposable;

/**
 * The tabs of one browser share one session cookie, so several streams of one session must each
 * keep their own consumer: one must never replace or remove another.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Stream consumers of one session")
class StreamServiceConsumersTest {

  private static final String SESSION_ID = "session-1";

  @Mock private PermissionService permissionService;
  @Mock private UserService userService;
  @Mock private AttackPathAccessControl attackPathAccessControl;
  @Mock private StreamClearanceService streamClearanceService;
  @Mock private StreamVisibilityService streamVisibilityService;

  private StreamService streamService;

  @BeforeEach
  void setUp() {
    streamService =
        new StreamService(
            permissionService,
            userService,
            attackPathAccessControl,
            streamClearanceService,
            streamVisibilityService,
            new ObjectMapper());
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> consumers() {
    return (Map<String, Object>) ReflectionTestUtils.getField(streamService, "consumers");
  }

  private Disposable openStream() {
    return streamService.makeDataFlux(SESSION_ID, Tenant.DEFAULT_TENANT_UUID).subscribe();
  }

  @Test
  @DisplayName("Two streams of one session both stay registered")
  void given_twoStreamsOfOneSession_should_keepBothConsumers() {
    // Act
    openStream();
    openStream();

    // Assert
    assertThat(consumers()).hasSize(2);
  }

  @Test
  @DisplayName("Closing one stream of a session keeps the other one")
  void given_oneOfTwoStreamsClosed_should_keepTheOtherConsumer() {
    // Arrange
    Disposable first = openStream();
    Disposable second = openStream();

    // Act
    first.dispose();

    // Assert
    assertThat(consumers()).hasSize(1);
    second.dispose();
    assertThat(consumers()).isEmpty();
  }

  @Test
  @DisplayName("Closing the newer stream of a session keeps the older one")
  void given_newerStreamClosed_should_keepTheOlderConsumer() {
    // Arrange
    Disposable older = openStream();
    Disposable newer = openStream();

    // Act
    newer.dispose();

    // Assert
    assertThat(consumers()).hasSize(1);
    older.dispose();
    assertThat(consumers()).isEmpty();
  }
}
