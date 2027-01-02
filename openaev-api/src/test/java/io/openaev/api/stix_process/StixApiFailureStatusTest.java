package io.openaev.api.stix_process;

import static io.openaev.api.stix_process.StixApi.RETRY_MESSAGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.aop.lock.LockAcquisitionException;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.opencti.errors.ConnectorError;
import io.openaev.rest.exception.ServiceUnavailableException;
import io.openaev.service.UserService;
import io.openaev.service.stix.StixService;
import io.openaev.stix.parsing.ParsingException;
import java.sql.SQLException;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;

/** The OpenCTI worker sends a bundle again, without end, on any status but 200 and 202. */
@ExtendWith(MockitoExtension.class)
@DisplayName("Status answered to OpenCTI when a bundle fails")
class StixApiFailureStatusTest {

  private static final TxCtx SCOPE = TxCtx.forTenant("tenant");

  @Mock private StixService stixService;
  @Mock private OpenCTIConnectorService openCTIService;
  @Mock private TenantWriteScopeResolver writeScopeResolver;
  @Mock private UserService userService;
  @InjectMocks private StixApi stixApi;

  static Stream<Exception> passingFailures() {
    return Stream.of(
        new LockAcquisitionException("already being processed"),
        new CannotCreateTransactionException("Could not open JPA EntityManager for transaction"),
        new DataIntegrityViolationException(
            "duplicate key", new SQLException("duplicate key", "23505")),
        new JpaSystemException(
            new RuntimeException(new SQLException("terminating connection", "25P03"))));
  }

  static Stream<Exception> permanentFailures() {
    return Stream.of(
        new ParsingException("malformed"),
        new ConnectorError("no active connector"),
        new IllegalStateException("bug"),
        new DataIntegrityViolationException("not null", new SQLException("not null", "23502")));
  }

  @ParameterizedTest
  @MethodSource("passingFailures")
  @DisplayName("given a passing failure, should ask for the bundle again and leave the work open")
  void given_passingFailure_should_askForTheBundleAgain(Exception failure) throws Exception {
    // Arrange
    CTIEvent event = eventFailingWith(failure);

    // Act & Assert
    assertThatThrownBy(() -> stixApi.processBundle(SCOPE, event))
        .isInstanceOf(ServiceUnavailableException.class)
        .hasMessage(RETRY_MESSAGE)
        .hasCause(failure);
    verify(openCTIService, never())
        .acknowledgeProcessedOfCoverage(anyString(), anyString(), anyBoolean(), anyString());
  }

  @ParameterizedTest
  @MethodSource("permanentFailures")
  @DisplayName("given a permanent failure, should report it on the work and not ask again")
  void given_permanentFailure_should_reportItAndNotAskAgain(Exception failure) throws Exception {
    // Arrange
    CTIEvent event = eventFailingWith(failure);

    // Act
    HttpStatusCode status = stixApi.processBundle(SCOPE, event).getStatusCode();

    // Assert
    assertThat(status).isEqualTo(HttpStatus.OK);
    verify(openCTIService)
        .acknowledgeProcessedOfCoverage(
            eq("work"), contains(failure.getMessage()), eq(true), eq("tenant"));
  }

  private CTIEvent eventFailingWith(Exception failure) throws Exception {
    when(writeScopeResolver.tenantForWrite(SCOPE, null)).thenReturn("tenant");
    when(stixService.processBundle(any(), anyString(), any())).thenThrow(failure);
    return new ObjectMapper()
        .readValue(
            """
            {"internal": {"work_id": "work"}, "event": {"stix_objects": "{}"}}
            """,
            CTIEvent.class);
  }
}
