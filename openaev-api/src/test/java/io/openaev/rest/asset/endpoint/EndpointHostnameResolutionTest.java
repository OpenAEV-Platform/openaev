package io.openaev.rest.asset.endpoint;

import static io.openaev.rest.asset.endpoint.EndpointApi.ENDPOINT_URI;
import static io.openaev.rest.asset.endpoint.EndpointApi.TENANT_ENDPOINT_URI;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.google.common.net.InetAddresses;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.security.ssrf.HostResolver;
import io.openaev.utils.mockUser.WithMockUser;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The route suspends the request transaction, so each test runs without a test transaction: the
 * mock user and its membership of the default tenant are committed before the request.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Hostname resolution of the asset form")
class EndpointHostnameResolutionTest extends IntegrationTest {

  private static final String PUBLIC_ADDRESS = "203.0.113.10";
  private static final String MIXED_HOSTNAME = "mixed.example.invalid";
  private static final String INTERNAL_HOSTNAME = "internal.example.invalid";

  enum UrlForm {
    PLAIN,
    TENANT_PREFIXED
  }

  private static String resolveAndReadBody(MockMvc mvc, UrlForm urlForm, String hostname)
      throws Exception {
    MockHttpServletRequestBuilder request =
        urlForm == UrlForm.PLAIN
            ? get(ENDPOINT_URI + "/resolve")
            : get(TENANT_ENDPOINT_URI + "/resolve", Tenant.DEFAULT_TENANT_UUID);
    return mvc.perform(request.param("hostname", hostname))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  @Nested
  @DisplayName("With internal targets not allowed")
  @TestPropertySource(properties = "openaev.asset.hostname-resolution-allow-internal-targets=false")
  @Import(InternalTargetsNotAllowed.FixedAnswerResolverConfiguration.class)
  class InternalTargetsNotAllowed {

    /**
     * Answers from a fixed table, so no test depends on the DNS of the machine. An address literal
     * answers itself, as {@link InetAddress#getAllByName(String)} does without a lookup.
     */
    @TestConfiguration
    static class FixedAnswerResolverConfiguration {

      private static final Map<String, List<String>> ANSWERS =
          Map.of(
              MIXED_HOSTNAME, List.of("10.1.2.3", PUBLIC_ADDRESS, "127.0.0.1", "fe80::1"),
              INTERNAL_HOSTNAME, List.of("192.168.1.10", "169.254.169.254", "fd00::1"));

      @Bean
      @Primary
      HostResolver fixedAnswerResolver() {
        return host -> {
          if (InetAddresses.isInetAddress(host)) {
            return new InetAddress[] {InetAddresses.forString(host)};
          }
          List<String> answer = ANSWERS.get(host);
          if (answer == null) {
            throw new UnknownHostException(host);
          }
          return answer.stream().map(InetAddresses::forString).toArray(InetAddress[]::new);
        };
      }
    }

    @Autowired private MockMvc mvc;

    static Stream<Arguments> answersWithInternalAddresses() {
      Map<String, List<String>> expectedByHostname =
          Map.of(
              "127.0.0.1",
              List.of(),
              "::1",
              List.of(),
              "10.0.0.1",
              List.of(),
              "169.254.169.254",
              List.of(),
              INTERNAL_HOSTNAME,
              List.of(),
              MIXED_HOSTNAME,
              List.of(PUBLIC_ADDRESS));
      return Arrays.stream(UrlForm.values())
          .flatMap(
              urlForm ->
                  expectedByHostname.entrySet().stream()
                      .map(entry -> Arguments.of(urlForm, entry.getKey(), entry.getValue())));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("answersWithInternalAddresses")
    @DisplayName("given internal answers should return only the public ones")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @WithMockUser(withCapabilities = Capability.ACCESS_ASSETS, autoJoinDefaultTenant = true)
    void given_internalAnswers_should_returnOnlyThePublicOnes(
        UrlForm urlForm, String hostname, List<String> expectedAddresses) throws Exception {
      // Act
      String body = resolveAndReadBody(mvc, urlForm, hostname);

      // Assert
      assertThatJson(body).isEqualTo(expectedAddresses);
    }

    @ParameterizedTest
    @EnumSource(UrlForm.class)
    @DisplayName("given a public answer should return it")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @WithMockUser(withCapabilities = Capability.ACCESS_ASSETS, autoJoinDefaultTenant = true)
    void given_publicAnswer_should_returnIt(UrlForm urlForm) throws Exception {
      // Act
      String body = resolveAndReadBody(mvc, urlForm, PUBLIC_ADDRESS);

      // Assert
      assertThatJson(body).isEqualTo(List.of(PUBLIC_ADDRESS));
    }
  }

  @Nested
  @DisplayName("With the default setting")
  class DefaultSetting {

    @Autowired private MockMvc mvc;

    @ParameterizedTest
    @EnumSource(UrlForm.class)
    @DisplayName("given an internal answer should return it")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @WithMockUser(withCapabilities = Capability.ACCESS_ASSETS, autoJoinDefaultTenant = true)
    void given_internalAnswer_should_returnIt(UrlForm urlForm) throws Exception {
      // Arrange
      String internalAddress = "10.0.0.1";

      // Act
      String body = resolveAndReadBody(mvc, urlForm, internalAddress);

      // Assert
      assertThatJson(body).isEqualTo(List.of(internalAddress));
    }
  }
}
