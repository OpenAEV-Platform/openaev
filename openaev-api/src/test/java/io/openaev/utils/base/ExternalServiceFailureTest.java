package io.openaev.utils.base;

import static io.openaev.utils.base.ExternalServiceFailure.AUTHENTICATION_REFUSED;
import static io.openaev.utils.base.ExternalServiceFailure.CONNECTION_FAILED;
import static io.openaev.utils.base.ExternalServiceFailure.SERVER_UNREACHABLE;
import static org.assertj.core.api.Assertions.assertThat;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("External service failure reasons")
class ExternalServiceFailureTest {

  static Stream<Arguments> failures() {
    return Stream.of(
        Arguments.of(
            "refusedAuthentication",
            new AuthenticationFailedException("535 5.7.8 Authentication credentials invalid"),
            AUTHENTICATION_REFUSED),
        Arguments.of(
            "refusedAuthenticationWrapped",
            new MessagingException(
                "Sending failed", new AuthenticationFailedException("535 5.7.8 rejected")),
            AUTHENTICATION_REFUSED),
        Arguments.of(
            "refusedConnectionWrapped",
            new MessagingException(
                "Couldn't connect to host, port: mail.internal, 25",
                new ConnectException("Connection refused")),
            SERVER_UNREACHABLE),
        Arguments.of(
            "unknownHostWrapped",
            new MessagingException(
                "Unknown SMTP host: mail.internal", new UnknownHostException("mail.internal")),
            SERVER_UNREACHABLE),
        Arguments.of(
            "noRouteToHostWrapped",
            new MessagingException(
                "Couldn't connect", new NoRouteToHostException("No route to host")),
            SERVER_UNREACHABLE),
        Arguments.of(
            "timeoutWrapped",
            new MessagingException("Read failed", new SocketTimeoutException("Read timed out")),
            SERVER_UNREACHABLE),
        Arguments.of(
            "otherMailFailure",
            new MessagingException("454 4.7.0 TLS not available"),
            CONNECTION_FAILED));
  }

  @ParameterizedTest(name = "given_{0}_should_reportItsFixedReason")
  @MethodSource("failures")
  void given_failure_should_reportItsFixedReason(
      String failureName, Exception failure, ExternalServiceFailure expected) {
    // Act
    ExternalServiceFailure reason = ExternalServiceFailure.of(failure);

    // Assert
    assertThat(reason).isEqualTo(expected);
  }
}
