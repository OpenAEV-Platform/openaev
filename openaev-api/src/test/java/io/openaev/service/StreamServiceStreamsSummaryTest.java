package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Summary of the open streams for the periodic log")
class StreamServiceStreamsSummaryTest {

  @Test
  @DisplayName("Counts the streams, the distinct users and the most streams one user holds")
  void given_streamsOfSeveralUsers_should_countStreamsUsersAndTheLargestHolder() {
    // Act
    String summary = StreamService.streamsSummary(List.of("u1", "u2", "u1", "u1"));

    // Assert
    assertThat(summary).isEqualTo("4 streams open for 2 users, at most 3 for one user");
  }

  @Test
  @DisplayName("Reports no stream when none is open")
  void given_noStream_should_reportZero() {
    // Act
    String summary = StreamService.streamsSummary(List.of());

    // Assert
    assertThat(summary).isEqualTo("0 streams open for 0 users, at most 0 for one user");
  }
}
