package io.openaev.executors.caldera.client;

import static io.openaev.executors.EdrClientTestHelper.givenReplies;
import static io.openaev.executors.EdrClientTestHelper.reply;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.architecture.JsonReferenceFiles;
import io.openaev.architecture.SentRequests;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.database.model.Injector;
import io.openaev.executors.caldera.config.CalderaExecutorConfig;
import io.openaev.utils.fixtures.InjectorFixture;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class CalderaExecutorClientTest {

  private final CalderaExecutorConfig config = mock(CalderaExecutorConfig.class);
  private final HttpClientFactory httpClientFactory = mock(HttpClientFactory.class);
  private final CloseableHttpClient httpClient = mock(CloseableHttpClient.class);
  private final CalderaExecutorClient client = new CalderaExecutorClient(config, httpClientFactory);

  @BeforeEach
  void setUp() {
    when(config.getRestApiV2Url()).thenReturn("https://caldera.example/api/v2");
    when(config.getPluginAccessApiUrl()).thenReturn("https://caldera.example/plugin/access");
    when(config.getApiKey()).thenReturn("api-key");
    when(httpClientFactory.httpClientCustom()).thenReturn(httpClient);
  }

  private static Injector injector() {
    Injector injector = InjectorFixture.createInjector("injector-id", "openaev", "openaev");
    injector.setExecutorCommands(
        Map.of(
            "Windows.x86_64", "windows command",
            "Linux.arm64", "linux command",
            "MacOS.x86_64", "mac command"));
    injector.setExecutorClearCommands(
        Map.of(
            "Windows.arm64", "windows clear",
            "Linux.x86_64", "linux clear",
            "MacOS.arm64", "mac clear"));
    return injector;
  }

  @Nested
  @DisplayName("JSON exchanged with Caldera (RFC-OAEV-0002)")
  class JsonExchange {

    static Stream<Arguments> callsReadingTheReply() {
      return Stream.of(
          Arguments.of("agents", (Consumer<CalderaExecutorClient>) CalderaExecutorClient::agents),
          Arguments.of(
              "abilities", (Consumer<CalderaExecutorClient>) CalderaExecutorClient::abilities),
          Arguments.of(
              "createSubprocessorAbility",
              (Consumer<CalderaExecutorClient>) c -> c.createSubprocessorAbility(injector())),
          Arguments.of(
              "createClearAbility",
              (Consumer<CalderaExecutorClient>) c -> c.createClearAbility(injector())));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("callsReadingTheReply")
    @Tag("rfc_oaev_0002_tst_011")
    @DisplayName("Fails with a plain runtime exception when the reply is not JSON")
    void given_malformedReply_should_throwRuntimeException(
        String method, Consumer<CalderaExecutorClient> call) throws Exception {
      // Arrange
      givenReplies(httpClient, reply(200, "not json {"));

      // Act & Assert
      assertThatThrownBy(() -> call.accept(client)).isExactlyInstanceOf(RuntimeException.class);
    }

    @Test
    @Tag("rfc_oaev_0002_tst_026")
    @DisplayName("Sends the reference request bodies to create the abilities and run one")
    void given_abilitiesAndExploit_should_sendReferenceBodies() throws Exception {
      // Arrange
      givenReplies(
          httpClient,
          reply(200, "{\"ability_id\":\"ability-1\"}"),
          reply(200, "{\"ability_id\":\"ability-2\"}"),
          reply(200, "{\"status\":\"complete\"}"));

      // Act
      assertThatCode(
              () -> {
                client.createSubprocessorAbility(injector());
                client.createClearAbility(injector());
                client.exploit(
                    "base64",
                    "paw-1",
                    "ability-1",
                    List.of(Map.of("trait", "execution.command", "value", "whoami")));
              })
          .doesNotThrowAnyException();

      // Assert
      JsonReferenceFiles.assertSameJson(
          "executors/caldera-exploit.json", SentRequests.capturedFrom(httpClient));
    }
  }
}
