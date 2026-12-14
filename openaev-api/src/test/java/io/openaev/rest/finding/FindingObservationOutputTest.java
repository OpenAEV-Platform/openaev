package io.openaev.rest.finding;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.database.model.FindingObservation;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("FindingService: the observation fields of an output entry (#10399)")
class FindingObservationOutputTest {

  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("Given an ISO 8601 time with or without offset should read it as an instant")
  void given_anIsoTime_should_readIt() throws Exception {
    Instant midnight = Instant.parse("2026-11-01T00:00:00Z");
    assertThat(observedAt("\"2026-11-01T00:00:00Z\"")).isEqualTo(midnight);
    assertThat(observedAt("\"2026-11-01T02:00:00+02:00\"")).isEqualTo(midnight);
    // Shodan writes its crawl timestamp without offset, in UTC
    assertThat(observedAt("\"2026-11-01T00:00:00.123456\""))
        .isEqualTo(Instant.parse("2026-11-01T00:00:00.123456Z"));
  }

  @Test
  @DisplayName("Given no time, a blank one or a malformed one should read none")
  void given_noUsableTime_should_readNone() throws Exception {
    assertThat(FindingService.observedAtOf(mapper.readTree("{}"))).isNull();
    assertThat(observedAt("\" \"")).isNull();
    assertThat(observedAt("\"yesterday\"")).isNull();
    assertThat(observedAt("12")).isNull();
  }

  @Test
  @DisplayName("Given an observation should be passive only when the entry says so")
  void given_anObservation_should_bePassiveOnlyWhenSaid() throws Exception {
    assertThat(observation("\"passive\"")).isEqualTo(FindingObservation.PASSIVE);
    assertThat(observation("\"PASSIVE \"")).isEqualTo(FindingObservation.PASSIVE);
    assertThat(observation("\"active\"")).isEqualTo(FindingObservation.ACTIVE);
    assertThat(observation("\"other\"")).isEqualTo(FindingObservation.ACTIVE);
    assertThat(FindingService.observationOf(mapper.readTree("{}")))
        .isEqualTo(FindingObservation.ACTIVE);
  }

  private Instant observedAt(String jsonValue) throws Exception {
    return FindingService.observedAtOf(mapper.readTree("{\"observed_at\":" + jsonValue + "}"));
  }

  private FindingObservation observation(String jsonValue) throws Exception {
    return FindingService.observationOf(mapper.readTree("{\"observation\":" + jsonValue + "}"));
  }
}
