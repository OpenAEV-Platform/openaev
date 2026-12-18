package io.openaev.aop.audit_log;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.aop.AccessControl;
import io.openaev.database.model.Action;
import io.openaev.database.model.EventStatus;
import io.openaev.database.model.ResourceType;
import jakarta.persistence.EntityManager;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.stream.Stream;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;

/**
 * Regression tests for the request-payload resolution of {@link AccessControlAuditLogAspect}.
 *
 * <p>Covers the Nuclei injector registration OOM: {@code InjectorApi.registerInjector} passes its
 * DTO via {@code @RequestPart} (multipart, because the endpoint also accepts an icon). The aspect
 * used to only recognise {@code @RequestBody}, so the payload was not captured as {@code input}.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AccessControlAuditLogAspect — request payload resolution")
class AccessControlAuditLogAspectPayloadTest {

  private static final String PAYLOAD_NAME = "Nuclei";

  @Mock private AuditLogger auditLogger;
  @Mock private ProceedingJoinPoint joinPoint;
  @Mock private MethodSignature methodSignature;
  @Mock private EntityManager entityManager;

  private AccessControlAuditLogAspect aspect;

  private ArgumentCaptor<JsonNode> inputCaptor;
  private ArgumentCaptor<JsonNode> outputCaptor;

  /** Payload DTO standing in for {@code InjectorCreateInput}. */
  record PayloadInput(String name, String type) {}

  /** Controller-like fixture exposing the annotation shapes the aspect must understand. */
  @SuppressWarnings("unused")
  static class SampleApi {

    @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.INJECTOR)
    void createWithRequestBody(@RequestBody PayloadInput input) {}

    // Mirrors InjectorApi.registerInjector
    @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.INJECTOR)
    void createWithRequestPart(
        @RequestPart("input") PayloadInput input,
        @RequestPart("icon") Optional<MultipartFile> file) {}

    @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.INJECTOR)
    void createWithModelAttribute(@ModelAttribute PayloadInput input) {}

    @AccessControl(actionPerformed = Action.CREATE, resourceType = ResourceType.INJECTOR)
    void createWithFileOnly(@RequestPart("icon") MultipartFile file) {}

    @AccessControl(actionPerformed = Action.DELETE, resourceType = ResourceType.INJECTOR)
    void deleteWithRequestBody(@RequestBody PayloadInput input) {}

    // Mirrors InjectApi.resolveInjectAttachmentDocument
    @AccessControl(actionPerformed = Action.RESOLVE, resourceType = ResourceType.INJECT_DOCUMENT)
    void resolveInjectAttachmentDocument(String injectId) {}
  }

  @BeforeEach
  void setup() {
    ObjectMapper objectMapper = new ObjectMapper();
    aspect =
        new AccessControlAuditLogAspect(
            auditLogger, objectMapper, new AuditObjectMapper(objectMapper));
    // Injected by @PersistenceContext in the application: the aspect flushes before logging.
    ReflectionTestUtils.setField(aspect, "entityManager", entityManager);

    inputCaptor = ArgumentCaptor.forClass(JsonNode.class);
    outputCaptor = ArgumentCaptor.forClass(JsonNode.class);

    lenient().when(auditLogger.isAuditLoggingEnabled()).thenReturn(true);
    lenient().when(auditLogger.isAuditLoggingValid(any())).thenReturn(true);
    lenient()
        .when(
            auditLogger.logAccessControlEvent(
                any(), any(), any(), anyString(), any(), any(), any()))
        .thenReturn(CompletableFuture.completedFuture(true));
  }

  private void invokeAspect(String methodName, String[] paramNames, Object... args)
      throws Throwable {
    invokeAspectReturning("ok", methodName, paramNames, args);
  }

  /**
   * Wires the mocked join point onto the given fixture method, makes it return {@code result} and
   * runs the aspect, then captures the {@code input} and {@code output} nodes handed to the audit
   * logger.
   */
  private void invokeAspectReturning(
      Object result, String methodName, String[] paramNames, Object... args) throws Throwable {
    Method method =
        java.util.Arrays.stream(SampleApi.class.getDeclaredMethods())
            .filter(m -> m.getName().equals(methodName))
            .findFirst()
            .orElseThrow();

    when(joinPoint.getSignature()).thenReturn(methodSignature);
    when(methodSignature.getMethod()).thenReturn(method);
    lenient().when(methodSignature.getParameterNames()).thenReturn(paramNames);
    when(joinPoint.getArgs()).thenReturn(args);
    when(joinPoint.proceed()).thenReturn(result);

    aspect.auditAround(joinPoint);

    verify(auditLogger)
        .logAccessControlEvent(
            any(AuditEventScope.class),
            any(EventStatus.class),
            any(ResourceType.class),
            anyString(),
            inputCaptor.capture(),
            outputCaptor.capture(),
            any());
  }

  @Nested
  @DisplayName("Payload annotation detection")
  class PayloadAnnotationDetection {

    @Test
    @DisplayName("@RequestPart payload is captured as input")
    void given_requestPartPayload_should_captureInput() throws Throwable {
      // Arrange
      PayloadInput payload = new PayloadInput(PAYLOAD_NAME, "openaev_nuclei");

      // Act
      invokeAspect(
          "createWithRequestPart",
          new String[] {"input", "file"},
          payload,
          Optional.<MultipartFile>empty());

      // Assert
      assertThat(inputCaptor.getValue()).isNotNull();
      assertThat(inputCaptor.getValue().path("name").asText()).isEqualTo(PAYLOAD_NAME);
    }

    @Test
    @DisplayName("@RequestBody payload is still captured as input (non-regression)")
    void given_requestBodyPayload_should_captureInput() throws Throwable {
      // Arrange
      PayloadInput payload = new PayloadInput(PAYLOAD_NAME, "openaev_nuclei");

      // Act
      invokeAspect("createWithRequestBody", new String[] {"input"}, payload);

      // Assert
      assertThat(inputCaptor.getValue().path("name").asText()).isEqualTo(PAYLOAD_NAME);
    }

    @Test
    @DisplayName("@ModelAttribute payload is captured as input")
    void given_modelAttributePayload_should_captureInput() throws Throwable {
      // Arrange
      PayloadInput payload = new PayloadInput(PAYLOAD_NAME, "openaev_nuclei");

      // Act
      invokeAspect("createWithModelAttribute", new String[] {"input"}, payload);

      // Assert
      assertThat(inputCaptor.getValue().path("name").asText()).isEqualTo(PAYLOAD_NAME);
    }

    @Test
    @DisplayName("a @RequestPart file is never selected as the payload")
    void given_multipartFileOnlyEndpoint_should_notCaptureFileAsInput() throws Throwable {
      // Arrange
      MultipartFile icon =
          new MockMultipartFile("icon", "icon.png", "image/png", new byte[] {1, 2, 3});

      // Act
      invokeAspect("createWithFileOnly", new String[] {"file"}, icon);

      // Assert
      assertThat(inputCaptor.getValue()).isNull();
    }
  }

  @Nested
  @DisplayName("Event scope filtering")
  class EventScopeFiltering {

    @Test
    @DisplayName("non-mutating scopes do not capture the payload as input")
    void given_deleteScope_should_notCaptureInput() throws Throwable {
      // Arrange / Act
      invokeAspect(
          "deleteWithRequestBody",
          new String[] {"input"},
          new PayloadInput(PAYLOAD_NAME, "openaev_nuclei"));

      // Assert
      assertThat(inputCaptor.getValue()).isNull();
    }
  }

  @Nested
  @DisplayName("Output resolution")
  class OutputResolution {

    static Stream<Arguments> streamedResponses() {
      return Stream.of(
          Arguments.of(
              "ResponseEntity body", (Function<InputStreamResource, Object>) ResponseEntity::ok),
          Arguments.of("bare resource", (Function<InputStreamResource, Object>) r -> r));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("streamedResponses")
    @DisplayName("a streamed resource is neither serialized nor consumed")
    void given_streamedResource_should_notSerializeNorConsumeIt(
        String shape, Function<InputStreamResource, Object> wrap) throws Throwable {
      // Arrange
      byte[] content = "document content".getBytes(StandardCharsets.UTF_8);
      InputStreamResource resource = new InputStreamResource(new ByteArrayInputStream(content));

      // Act
      invokeAspectReturning(
          wrap.apply(resource),
          "resolveInjectAttachmentDocument",
          new String[] {"injectId"},
          "inject-id");

      // Assert
      assertThat(outputCaptor.getValue()).isNull();
      assertThat(resource.getInputStream().readAllBytes()).isEqualTo(content);
    }
  }
}
