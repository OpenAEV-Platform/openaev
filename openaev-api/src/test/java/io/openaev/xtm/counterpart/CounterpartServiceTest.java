package io.openaev.xtm.counterpart;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.xtm.counterpart.CounterpartService.Resolution;
import io.openaev.xtm.counterpart.CounterpartService.Status;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CounterpartServiceTest {

  /** A product double: knows T1059 only, counts its calls, can be switched off or broken. */
  static class FakeProvider implements CounterpartProvider {
    boolean connected = true;
    boolean broken = false;
    final List<Collection<String>> calls = new ArrayList<>();

    @Override
    public String product() {
      return "opencti";
    }

    @Override
    public Optional<String> connectedUrl(String tenantId) {
      return connected ? Optional.of("https://octi/") : Optional.empty();
    }

    @Override
    public boolean supports(CounterpartKind kind) {
      return true;
    }

    @Override
    public Map<String, Counterpart> resolve(
        String tenantId, CounterpartKind kind, Collection<String> keys)
        throws CounterpartUnavailableException {
      calls.add(List.copyOf(keys));
      if (broken) {
        throw new CounterpartUnavailableException("down");
      }
      Map<String, Counterpart> found = new HashMap<>();
      if (keys.contains("T1059")) {
        found.put(
            "T1059",
            new Counterpart(
                "T1059", "opencti", "id-1", "Attack-Pattern", "Command", "https://octi/x"));
      }
      for (String host : List.of("lab-web-01", "lab-db-01", "lab-db-01.lab.local")) {
        if (keys.contains(host)) {
          found.put(
              host,
              new Counterpart(
                  host, "opencti", "id-" + host, "System", host, "https://octi/" + host));
        }
      }
      return found;
    }
  }

  @Test
  @DisplayName("an fqdn asset key is found by its short name and answered under the key asked")
  void assetFoundByShortName() {
    FakeProvider provider = new FakeProvider();
    CounterpartService service = new CounterpartService(List.of(provider));

    List<Resolution> out =
        service.resolve("t", "user", CounterpartKind.ASSET, List.of("Lab-Web-01.lab.local"));

    assertThat(out).hasSize(1);
    assertThat(out.get(0).key()).isEqualTo("lab-web-01.lab.local");
    assertThat(out.get(0).status()).isEqualTo(Status.MATCH);
    assertThat(out.get(0).counterpart().key()).isEqualTo("lab-web-01.lab.local");
    assertThat(out.get(0).counterpart().url()).isEqualTo("https://octi/lab-web-01");
    assertThat(provider.calls).containsExactly(List.of("lab-web-01.lab.local", "lab-web-01"));
  }

  @Test
  @DisplayName("an exact asset match wins over the short name")
  void assetExactMatchWins() {
    FakeProvider provider = new FakeProvider();
    CounterpartService service = new CounterpartService(List.of(provider));

    List<Resolution> out =
        service.resolve("t", "user", CounterpartKind.ASSET, List.of("lab-db-01.lab.local"));

    assertThat(out.get(0).status()).isEqualTo(Status.MATCH);
    assertThat(out.get(0).counterpart().url()).isEqualTo("https://octi/lab-db-01.lab.local");
  }

  @Test
  @DisplayName("only a dotted asset hostname has a short-name fallback")
  void fallback() {
    assertThat(CounterpartKind.ASSET.fallback("lab-web-01.lab.local")).isEqualTo("lab-web-01");
    assertThat(CounterpartKind.ASSET.fallback("lab-web-01")).isNull();
    assertThat(CounterpartKind.ASSET.fallback("10.0.0.12")).isNull();
    assertThat(CounterpartKind.ASSET.fallback("fe80::1")).isNull();
    assertThat(CounterpartKind.ASSET.fallback(".local")).isNull();
    assertThat(CounterpartKind.ASSET.fallback("host.")).isNull();
    assertThat(CounterpartKind.VULNERABILITY.fallback("CVE-2024.1")).isNull();
  }

  @Test
  @DisplayName("a match carries the deep link, a miss is no_match, keys are normalised")
  void matchAndMiss() {
    FakeProvider provider = new FakeProvider();
    CounterpartService service = new CounterpartService(List.of(provider));

    List<Resolution> out =
        service.resolve(
            "t", "user", CounterpartKind.ATTACK_PATTERN, List.of(" t1059 ", "T9999", ""));

    assertThat(out).hasSize(2);
    assertThat(out.get(0).status()).isEqualTo(Status.MATCH);
    assertThat(out.get(0).counterpart().url()).isEqualTo("https://octi/x");
    assertThat(out.get(1).status()).isEqualTo(Status.NO_MATCH);
    assertThat(provider.calls).containsExactly(List.of("T1059", "T9999"));
  }

  @Test
  @DisplayName("a second lookup of the same keys is served from the cache, misses included")
  void cached() {
    FakeProvider provider = new FakeProvider();
    CounterpartService service = new CounterpartService(List.of(provider));

    service.resolve("t", "user", CounterpartKind.ATTACK_PATTERN, List.of("T1059", "T9999"));
    List<Resolution> again =
        service.resolve("t", "user", CounterpartKind.ATTACK_PATTERN, List.of("T1059", "T9999"));

    assertThat(provider.calls).hasSize(1);
    assertThat(again).extracting(Resolution::status).containsExactly(Status.MATCH, Status.NO_MATCH);
  }

  @Test
  @DisplayName("a tenant without the product answers not_connected and calls nothing")
  void notConnected() {
    FakeProvider provider = new FakeProvider();
    provider.connected = false;
    CounterpartService service = new CounterpartService(List.of(provider));

    List<Resolution> out =
        service.resolve("t", "user", CounterpartKind.VULNERABILITY, List.of("CVE-1"));

    assertThat(out).extracting(Resolution::status).containsExactly(Status.NOT_CONNECTED);
    assertThat(provider.calls).isEmpty();
    assertThat(service.connections("t").get(0).connected()).isFalse();
  }

  @Test
  @DisplayName("an unreachable product answers unavailable and is retried on the next lookup")
  void unavailableIsNotCached() {
    FakeProvider provider = new FakeProvider();
    provider.broken = true;
    CounterpartService service = new CounterpartService(List.of(provider));

    List<Resolution> out =
        service.resolve("t", "user", CounterpartKind.ATTACK_PATTERN, List.of("T1059"));
    assertThat(out).extracting(Resolution::status).containsExactly(Status.UNAVAILABLE);

    provider.broken = false;
    List<Resolution> retried =
        service.resolve("t", "user", CounterpartKind.ATTACK_PATTERN, List.of("T1059"));
    assertThat(retried).extracting(Resolution::status).containsExactly(Status.MATCH);
    assertThat(provider.calls).hasSize(2);
  }

  @Test
  @DisplayName("the kind decides the normalisation of a key")
  void normalisation() {
    assertThat(CounterpartKind.VULNERABILITY.normalise("cve-2024-1")).isEqualTo("CVE-2024-1");
    assertThat(CounterpartKind.ASSET.normalise(" Host-01.Corp ")).isEqualTo("host-01.corp");
    assertThat(CounterpartKind.THREAT.normalise("report--AbC")).isEqualTo("report--AbC");
    assertThat(CounterpartKind.ATTACK_PATTERN.normalise("  ")).isNull();
  }
}
