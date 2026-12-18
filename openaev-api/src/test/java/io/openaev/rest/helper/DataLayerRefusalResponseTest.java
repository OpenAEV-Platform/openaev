package io.openaev.rest.helper;

import static io.openaev.rest.payload.PayloadApi.TENANT_PAYLOAD_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.IntegrationTest;
import io.openaev.aop.lock.LockAcquisitionException;
import io.openaev.database.model.Tenant;
import io.openaev.integration.ManagerFactory;
import io.openaev.integration.impl.injectors.openaev.OpenaevInjectorIntegrationFactory;
import io.openaev.rest.exception.ConflictException;
import io.openaev.rest.exception.ResourceInUseException;
import io.openaev.rest.payload.form.PayloadCreateInput;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.BuiltinConnectorRegistration;
import io.openaev.utils.fixtures.PayloadInputFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import org.hibernate.TransientObjectException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * A refusal of the data layer (an integrity violation, a lock held by another request, a resource
 * in use) answers with its type and fixed texts: the statement, the table, the constraint and the
 * values of the refused write are in the exception only.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Data-layer refusal responses")
class DataLayerRefusalResponseTest extends IntegrationTest {

  private static final String STATEMENT_TEXT = "insert";
  private static final String PAYLOADS_TABLE = "payloads";
  private static final String CLEANUP_CONSTRAINT = "chk_payload_cleanup_cmd_consistency";
  private static final String NAME_COLUMN_TYPE = "character varying";
  private static final int NAME_COLUMN_LENGTH = 255;

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;
  @Autowired private ManagerFactory managerFactory;

  // The payload route needs the caller in the default tenant and its payload injector.
  @BeforeEach
  void registerPayloadInjector() throws Exception {
    tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    builtinConnectorRegistration.register(
        openaevInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    managerFactory.getManager(Tenant.DEFAULT_TENANT_UUID).monitorIntegrations();
  }

  @Nested
  @TestInstance(PER_CLASS)
  @DisplayName("Payload creation route")
  class PayloadCreationRoute {

    // Each case names the input it changes and the texts of the refused write.
    Stream<Arguments> refusedWrites() {
      String checkName = "refusal-" + UUID.randomUUID();
      String longName = "refusal-" + UUID.randomUUID() + "x".repeat(NAME_COLUMN_LENGTH);
      return Stream.of(
          Arguments.of(
              "check constraint",
              (Consumer<PayloadCreateInput>)
                  input -> {
                    input.setName(checkName);
                    input.setCleanupExecutor("sh");
                    input.setCleanupCommand(null);
                  },
              "ConstraintViolationException",
              List.of(STATEMENT_TEXT, PAYLOADS_TABLE, CLEANUP_CONSTRAINT, checkName)),
          Arguments.of(
              "value longer than its column",
              (Consumer<PayloadCreateInput>) input -> input.setName(longName),
              "DataIntegrityViolationException",
              List.of(STATEMENT_TEXT, PAYLOADS_TABLE, NAME_COLUMN_TYPE)));
    }

    // The request owns its transaction, as in production: the database aborts the transaction of a
    // refused statement, and a shared test transaction carries that abort into the test.
    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedWrites")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("a refused write answers its type and none of the texts of the write")
    void given_refusedWrite_should_answerWithoutTheTextsOfTheWrite(
        String refusal, Consumer<PayloadCreateInput> change, String type, List<String> writeTexts)
        throws Exception {
      // Arrange
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of());
      change.accept(input);

      // Act
      MvcResult result = createPayload(input);
      String body = result.getResponse().getContentAsString();

      // Assert
      assertThat(result.getResponse().getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
      assertThat(exceptionText(result.getResolvedException()))
          .as("the exception carries the texts of the write")
          .contains(writeTexts);
      assertThat(body).as("the answer carries none of them").doesNotContain(writeTexts);
      assertThatJson(body).node("type").isEqualTo(type);
      assertThatJson(body).node("message").isString().isNotBlank();
      assertThatJson(body).node("error").isString().isNotBlank();
    }
  }

  @Nested
  @TestInstance(PER_CLASS)
  @DisplayName("Lock and in-use refusals")
  class LockAndInUseRefusals {

    private static final String LOCK_KEY = UUID.randomUUID().toString();
    private static final String IN_USE_MESSAGE = "Remove the dependencies of this element first.";
    private static final String MODEL_CLASS = "io.openaev.database.model.Team";

    private final Logger logger = (Logger) LoggerFactory.getLogger(RestBehavior.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level configuredLevel;

    @BeforeEach
    void captureLog() {
      configuredLevel = logger.getLevel();
      logger.setLevel(Level.DEBUG);
      appender.list.clear();
      appender.start();
      logger.addAppender(appender);
    }

    @AfterEach
    void releaseLog() {
      logger.detachAppender(appender);
      logger.setLevel(configuredLevel);
    }

    // Exceptions shaped as LockAspect and TeamService raise them; no route holds a lock or a
    // detached dependency on demand.
    Stream<Arguments> refusals() {
      return Stream.of(
          Arguments.of(
              "lock held by another request",
              (Function<RestBehavior, ViolationErrorBag>)
                  handler ->
                      handler.handleIntegrityException(
                          new LockAcquisitionException(
                              "Failed to acquire lock - key: " + LOCK_KEY)),
              "LockAcquisitionException",
              null,
              LOCK_KEY),
          Arguments.of(
              "resource in use",
              (Function<RestBehavior, ViolationErrorBag>)
                  handler ->
                      handler.handleResourceInUseExceptions(
                          new ResourceInUseException(
                              IN_USE_MESSAGE,
                              new TransientObjectException(
                                  "persistent instance references an unsaved transient instance"
                                      + " of '"
                                      + MODEL_CLASS
                                      + "'"))),
              "ResourceInUseException",
              IN_USE_MESSAGE,
              MODEL_CLASS));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusals")
    @DisplayName("a lock or in-use refusal answers its type and none of the exception texts")
    void given_lockOrInUseRefusal_should_answerWithoutTheExceptionTexts(
        String refusal,
        Function<RestBehavior, ViolationErrorBag> handle,
        String type,
        String applicationMessage,
        String internalText) {
      // Act
      ViolationErrorBag bag = handle.apply(new RestBehavior());

      // Assert
      assertThat(bag.getType()).isEqualTo(type);
      assertThat(List.of(bag.getMessage(), bag.getError()))
          .as("the answer carries none of the exception texts")
          .noneMatch(field -> field.contains(internalText));
      assertThat(bag.getError()).isNotBlank();
      if (applicationMessage != null) {
        assertThat(bag.getMessage()).isEqualTo(applicationMessage);
      }
      assertThat(appender.list)
          .as("the server log carries the exception")
          .anyMatch(
              event ->
                  event.getThrowableProxy() instanceof ThrowableProxy proxy
                      && exceptionText(proxy.getThrowable()).contains(internalText));
    }
  }

  @Nested
  @DisplayName("Controls")
  class Controls {

    @Test
    @DisplayName("a valid payload is created on the same route")
    void given_validPayload_should_createIt() throws Exception {
      // Arrange
      PayloadCreateInput input =
          PayloadInputFixture.createDefaultPayloadCreateInputForCommandLine(List.of());
      input.setName("refusal-control-" + UUID.randomUUID());

      // Act
      MvcResult result = createPayload(input);

      // Assert
      assertThat(result.getResponse().getStatus()).isEqualTo(HttpStatus.OK.value());
      assertThatJson(result.getResponse().getContentAsString())
          .node("payload_name")
          .isEqualTo(input.getName());
    }

    @Test
    @DisplayName("an application conflict answers its own reason")
    void given_applicationConflict_should_answerItsReason() {
      // Arrange
      String reason = "The element changed since it was read.";

      // Act
      var response = new RestBehavior().handleConflictException(new ConflictException(reason));

      // Assert
      assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
      assertThat(response.getBody()).isNotNull();
      assertThat(response.getBody().getMessage()).isEqualTo(reason);
    }
  }

  private MvcResult createPayload(PayloadCreateInput input) throws Exception {
    return mvc.perform(
            post(TENANT_PAYLOAD_URI, Tenant.DEFAULT_TENANT_UUID)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .with(csrf()))
        .andReturn();
  }

  private static String exceptionText(Throwable exception) {
    List<String> messages = new ArrayList<>();
    for (Throwable current = exception; current != null; current = current.getCause()) {
      messages.add(String.valueOf(current.getMessage()));
    }
    return String.join("\n", messages);
  }
}
