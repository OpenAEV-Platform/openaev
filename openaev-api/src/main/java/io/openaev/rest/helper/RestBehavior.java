package io.openaev.rest.helper;

import static io.openaev.config.OpenAEVAnonymous.ANONYMOUS;
import static io.openaev.config.SessionHelper.currentUser;
import static io.openaev.utils.SecurityUtils.validateJFrogUri;

import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import io.openaev.aop.audit_log.AuditLogFailureException;
import io.openaev.aop.lock.LockAcquisitionException;
import io.openaev.api.threat_arsenal.ThreatArsenalApi;
import io.openaev.api.threat_arsenal.ThreatArsenalApiExporter;
import io.openaev.config.TenantFilteringException;
import io.openaev.database.model.User;
import io.openaev.database.repository.UserRepository;
import io.openaev.ee.EnterpriseEditionException;
import io.openaev.exception.ActionRefusedException;
import io.openaev.exception.UnknownEngineFieldException;
import io.openaev.ratelimit.aop.RateLimitAspect;
import io.openaev.ratelimit.exception.RateLimitedException;
import io.openaev.rest.exception.*;
import io.openaev.rest.mapper.MapperApi;
import io.openaev.security.error.AuthenticationError;
import io.openaev.service.account.AccountNotAddableException;
import io.openaev.service.exception.TooManyStreamsException;
import io.openaev.stix.parsing.ParsingException;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.annotation.Resource;
import jakarta.persistence.EntityNotFoundException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Hibernate;
import org.hibernate.exception.ConstraintViolationException;
import org.springdoc.api.ErrorMessage;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.reactive.function.UnsupportedMediaTypeException;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Base class for all REST controllers in the app. Note controllers inheriting are globally rate
 * limited ({@link RateLimitAspect}).
 */
@RestControllerAdvice
@Slf4j
public class RestBehavior {

  /** Response header carrying the base64 RSA/SHA-256 signature of a served binary. */
  public static final String SIGNATURE_HEADER = "X-Signature-Sha256-Rsa";

  /** Response header carrying the release version of a served binary. */
  public static final String VERSION_HEADER = "X-Release-Version";

  // A version the installer scripts can compare: two to four dot-separated numbers of at most nine
  // digits, which is what Windows PowerShell's [version] parses.
  private static final Pattern COMPARABLE_RELEASE_VERSION =
      Pattern.compile("\\d{1,9}(\\.\\d{1,9}){1,3}");

  @Resource protected ObjectMapper mapper;

  // Build the mapping between json specific name and the actual database field name
  private Map<String, String> buildJsonMappingFields(MethodArgumentNotValidException ex) {
    Class<?> inputClass = Objects.requireNonNull(ex.getBindingResult().getTarget()).getClass();
    return buildJsonMappingFields(inputClass);
  }

  // Internal-name -> JSON-name mapping for a bound input class, shared by the two validation
  // handlers. The merge function keeps a duplicate internal name from failing the collector with an
  // IllegalStateException inside the handler (which would turn the 400 into a 500).
  private Map<String, String> buildJsonMappingFields(Class<?> inputClass) {
    JavaType javaType = mapper.getTypeFactory().constructType(inputClass);
    BeanDescription beanDescription = mapper.getSerializationConfig().introspect(javaType);
    return beanDescription.findProperties().stream()
        .collect(
            Collectors.toMap(
                BeanPropertyDefinition::getInternalName,
                BeanPropertyDefinition::getName,
                (existing, ignored) -> existing));
  }

  // -- 400 BAD_REQUEST --

  static final String TENANT_ACCESS_DENIED = "TENANT_ACCESS_DENIED";

  private static final int MAX_REJECTED_VALUE_LENGTH = 100;
  private static final int MAX_UNREADABLE_DETAIL_LENGTH = 300;

  // Bound the caller-supplied rejected value echoed back in the 400 body / logs
  private static String abbreviateRejectedValue(Object value) {
    String rendered = String.valueOf(value);
    return rendered.length() <= MAX_REJECTED_VALUE_LENGTH
        ? rendered
        : rendered.substring(0, MAX_REJECTED_VALUE_LENGTH) + "...";
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ErrorMessage> handleHttpMessageNotReadable(
      HttpMessageNotReadableException ex) {
    String detail = unreadableBodyDetail(ex);
    log.warn("HttpMessageNotReadableException: {}", detail, ex);
    return new ResponseEntity<>(new ErrorMessage(detail), HttpStatus.BAD_REQUEST);
  }

  private static String unreadableBodyDetail(HttpMessageNotReadableException ex) {
    InvalidFormatException ife = findDeepestCause(ex, InvalidFormatException.class);
    if (ife != null) {
      return invalidFormatDetail(ife);
    }
    // @JsonCreator methods throw IllegalArgumentException; Jackson wraps that in
    // ValueInstantiationException / JsonMappingException. Surface the creator message so clients
    // get an actionable 400 instead of the generic "Malformed or unreadable request body".
    IllegalArgumentException iae = findDeepestCause(ex, IllegalArgumentException.class);
    if (iae != null && iae.getMessage() != null && !iae.getMessage().isBlank()) {
      return abbreviateMessage(iae.getMessage());
    }
    return "Malformed or unreadable request body";
  }

  private static String invalidFormatDetail(InvalidFormatException ife) {
    // Render array indices attached to their parent segment: filters[0].operator
    StringBuilder pathBuilder = new StringBuilder();
    for (var ref : ife.getPath()) {
      if (ref.getFieldName() != null) {
        if (pathBuilder.length() > 0) {
          pathBuilder.append('.');
        }
        pathBuilder.append(ref.getFieldName());
      } else {
        pathBuilder.append('[').append(ref.getIndex()).append(']');
      }
    }
    return "Invalid value '%s' for field '%s'"
        .formatted(abbreviateRejectedValue(ife.getValue()), pathBuilder.toString());
  }

  private static String abbreviateMessage(String message) {
    return message.length() <= MAX_UNREADABLE_DETAIL_LENGTH
        ? message
        : message.substring(0, MAX_UNREADABLE_DETAIL_LENGTH) + "...";
  }

  // Returns the deepest matching cause: outer wrappers (Spring, Jackson) restate the original
  // message with framework noise, so the root cause carries the actionable text. The
  // identity-based visited set guards against cyclic cause chains.
  private static <T extends Throwable> T findDeepestCause(Throwable throwable, Class<T> type) {
    T deepest = null;
    Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    Throwable current = throwable;
    while (current != null && visited.add(current)) {
      if (type.isInstance(current)) {
        deepest = type.cast(current);
      }
      current = current.getCause();
    }
    return deepest;
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ValidationErrorBag handleValidationExceptions(MethodArgumentNotValidException ex) {
    Map<String, String> jsonFieldsMapping = buildJsonMappingFields(ex);
    ValidationErrorBag bag = new ValidationErrorBag();
    ValidationError errors = new ValidationError();
    Map<String, ValidationContent> errorsBag = new HashMap<>();
    List<String> summaryParts = new ArrayList<>();
    ex.getBindingResult()
        .getAllErrors()
        .forEach(
            (error) -> {
              // Class-level constraints (cross-field validators) surface as ObjectError, not
              // FieldError: an unconditional cast would turn this 400 into a 500. Label those
              // with the validated object's name instead. The raw-name fallback also keeps the
              // children key non-null for nested/indexed field paths absent from the flat JSON
              // mapping - Jackson refuses to serialize a null map key, which was another 500.
              String rawName =
                  error instanceof FieldError fieldError
                      ? fieldError.getField()
                      : error.getObjectName();
              String label = jsonFieldsMapping.getOrDefault(rawName, rawName);
              String errorMessage = error.getDefaultMessage();
              // getDefaultMessage() is nullable and ValidationContent wraps it in List.of(),
              // which rejects null - degrade to a generic reason instead of a 500.
              errorsBag.put(
                  label,
                  new ValidationContent(errorMessage == null ? "Invalid value" : errorMessage));
              summaryParts.add(summaryPart(label, errorMessage));
            });
    errors.setChildren(errorsBag);
    bag.setErrors(errors);
    // Replace the generic "Validation Failed" top-level message with a concise
    // summary of the per-field reasons. Those reasons otherwise live only in
    // errors.children, so any client that reads just "message" - the frontend
    // toast, a plain API caller, an AI agent's tool wrapper - gets an opaque 400
    // and cannot self-correct (the exact "why did the arsenal fork bad-request"
    // pain). The per-field children bag is left unchanged for structured clients.
    bag.setMessage(summarizeValidationErrors(summaryParts));
    return bag;
  }

  private static final int MAX_VALIDATION_SUMMARY_LENGTH = 300;
  private static final int MAX_VALIDATION_SUMMARY_PARTS = 8;

  // One "label: reason" summary entry, degrading to whichever half is present so a
  // constraint without a default message never renders as "field: null".
  private static String summaryPart(String label, String message) {
    boolean hasLabel = label != null && !label.isBlank();
    boolean hasMessage = message != null && !message.isBlank();
    if (hasLabel && hasMessage) {
      return label + ": " + message;
    }
    if (hasLabel) {
      return label;
    }
    return hasMessage ? message : null;
  }

  // Collapse control characters and whitespace runs to single spaces: the summary must
  // stay a single line whatever a constraint message contains, so it is safe to log and
  // to render in a toast.
  private static String sanitizeSummaryText(String text) {
    return text.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
  }

  // Fold the per-field validation reasons into one human-readable top-level
  // message. Bounded in count and length so the response stays small and
  // log-safe; falls back to the generic message when nothing usable was
  // collected (so an empty binding result is never surfaced as a blank reason).
  private static String summarizeValidationErrors(List<String> parts) {
    // Deduplicated and sorted: bean validation reports violations in no guaranteed order,
    // so sorting keeps the message stable for identical payloads.
    List<String> usable =
        parts.stream()
            .filter(Objects::nonNull)
            .map(RestBehavior::sanitizeSummaryText)
            .filter(p -> !p.isBlank())
            .distinct()
            .sorted()
            .toList();
    if (usable.isEmpty()) {
      return "Validation Failed";
    }
    String joined =
        usable.stream().limit(MAX_VALIDATION_SUMMARY_PARTS).collect(Collectors.joining("; "));
    if (usable.size() > MAX_VALIDATION_SUMMARY_PARTS) {
      joined += " (+" + (usable.size() - MAX_VALIDATION_SUMMARY_PARTS) + " more)";
    }
    // Truncate INCLUDING the ellipsis so the advertised bound is a real bound.
    return joined.length() <= MAX_VALIDATION_SUMMARY_LENGTH
        ? joined
        : joined.substring(0, MAX_VALIDATION_SUMMARY_LENGTH - 3) + "...";
  }

  // Spring 6.2 routes controller method validation through HandlerMethodValidationException, NOT
  // MethodArgumentNotValidException, whenever a handler mixes a method-level constraint with a
  // cascaded body - e.g. updateAction's `@NotBlank @PathVariable actionId` alongside a
  // `@Valid @RequestBody`. RestBehavior does not extend ResponseEntityExceptionHandler, so with no
  // handler for this class the class-level default applies and the body's "message" is empty
  // (unless server.error.include-message=always, which this codebase deliberately does not set) -
  // the opaque "Bad request" a plain API caller or an AI agent's tool wrapper cannot self-correct
  // from (the exact "why did the arsenal fork bad-request" pain). Mirror the
  // MethodArgumentNotValidException handler: per-field children plus a concise summarized message.
  // The exception's own status is preserved rather than hard-coding 400: Spring supplies 500 when
  // the failure is a controller RETURN VALUE constraint (a broken server-side contract, not a
  // client mistake), and that must not be downgraded to a client error.
  @ExceptionHandler(HandlerMethodValidationException.class)
  public ResponseEntity<ValidationErrorBag> handleHandlerMethodValidationException(
      HandlerMethodValidationException ex) {
    ValidationErrorBag bag = new ValidationErrorBag();
    bag.setCode(ex.getStatusCode().value());
    ValidationError errors = new ValidationError();
    Map<String, ValidationContent> errorsBag = new HashMap<>();
    List<String> summaryParts = new ArrayList<>();
    for (ParameterValidationResult result : ex.getParameterValidationResults()) {
      // A cascaded @Valid bean argument reports FieldError/ObjectError, whose label needs the JSON
      // property name; a direct value constraint (@PathVariable / @RequestParam) reports a plain
      // resolvable, whose best label is the parameter name.
      Map<String, String> jsonFieldsMapping = jsonMappingForArgument(result.getArgument());
      String valueParameterLabel = parameterLabel(result);
      for (MessageSourceResolvable error : result.getResolvableErrors()) {
        String rawName =
            error instanceof FieldError fieldError
                ? fieldError.getField()
                : error instanceof ObjectError objectError
                    ? objectError.getObjectName()
                    : valueParameterLabel;
        collectValidationError(
            errorsBag, summaryParts, jsonFieldsMapping.getOrDefault(rawName, rawName), error);
      }
    }
    // Method-level cross-parameter constraints (rejecting a combination of arguments) are
    // reported separately from the per-parameter results; without this they would degrade to
    // the generic "Validation Failed" fallback with empty children.
    for (MessageSourceResolvable error : ex.getCrossParameterValidationResults()) {
      collectValidationError(errorsBag, summaryParts, "parameters", error);
    }
    errors.setChildren(errorsBag);
    bag.setErrors(errors);
    bag.setMessage(summarizeValidationErrors(summaryParts));
    if (ex.getStatusCode().is5xxServerError()) {
      // A rejected return value is a server-side bug: keep it visible in production logs.
      log.error("HandlerMethodValidationException (return value): {}", bag.getMessage(), ex);
    } else {
      log.debug("HandlerMethodValidationException: {}", bag.getMessage(), ex);
    }
    return new ResponseEntity<>(bag, ex.getStatusCode());
  }

  // One children entry plus one summary part per violation. Children entries MERGE on a duplicate
  // label (the same field rejected by two constraints, or two unnamed parameters sharing a
  // degraded label) so no reason is silently clobbered. getDefaultMessage() is nullable and
  // ValidationContent wraps it in List.of(), which rejects null - degrade to a generic reason
  // instead of a 500, as the sibling MethodArgumentNotValidException handler does.
  private static void collectValidationError(
      Map<String, ValidationContent> errorsBag,
      List<String> summaryParts,
      String label,
      MessageSourceResolvable error) {
    String errorMessage = error.getDefaultMessage();
    ValidationContent content =
        new ValidationContent(errorMessage == null ? "Invalid value" : errorMessage);
    errorsBag.merge(label, content, RestBehavior::mergeValidationContents);
    summaryParts.add(summaryPart(label, errorMessage));
  }

  private static ValidationContent mergeValidationContents(
      ValidationContent existing, ValidationContent added) {
    ValidationContent merged = new ValidationContent();
    merged.setErrors(
        Stream.concat(existing.getErrors().stream(), added.getErrors().stream())
            .distinct()
            .toList());
    return merged;
  }

  // Best-effort internal-name -> JSON-name mapping for a validated bean argument. Empty when the
  // argument is null (a direct value constraint) or introspection fails, so labeling degrades to
  // the raw field/parameter name instead of throwing a second time inside the handler.
  private Map<String, String> jsonMappingForArgument(Object argument) {
    if (argument == null) {
      return Map.of();
    }
    try {
      return buildJsonMappingFields(argument.getClass());
    } catch (RuntimeException ignored) {
      return Map.of();
    }
  }

  // Parameter name for a value-level constraint, degrading to the JDK-style positional argN label
  // when the name is unavailable (sources not compiled with -parameters): a bare type simple name
  // could collide across parameters (e.g. two String parameters) and clobber children entries.
  // Never null so the children key stays valid (Jackson refuses to serialize a null map key, which
  // would be a 500).
  private static String parameterLabel(ParameterValidationResult result) {
    MethodParameter parameter = result.getMethodParameter();
    String name = parameter.getParameterName();
    if (name != null && !name.isBlank()) {
      return name;
    }
    int index = parameter.getParameterIndex();
    // Index -1 is the method return value, which has no position to point at - the declared type
    // is the most useful label left.
    return index >= 0 ? "arg" + index : parameter.getParameterType().getSimpleName();
  }

  @ResponseStatus(code = HttpStatus.TOO_MANY_REQUESTS)
  @ExceptionHandler(RateLimitedException.class)
  public ResponseEntity<Object> handleRateLimitingException(RateLimitedException ex) {
    String reset = String.valueOf(ex.getReset());
    return ResponseEntity.of(ProblemDetail.forStatus(HttpStatus.TOO_MANY_REQUESTS))
        .header("RateLimit-Limit", String.valueOf(ex.getQuota()))
        .header("RateLimit-Remaining", String.valueOf(ex.getRemaining()))
        .header("RateLimit-Reset", reset)
        .header(HttpHeaders.RETRY_AFTER, reset)
        .build();
  }

  // No body: the client asks for text/event-stream, which no body type of this answer matches.
  @ExceptionHandler(TooManyStreamsException.class)
  public ResponseEntity<Void> handleTooManyStreamsException(TooManyStreamsException ex) {
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .header(
            HttpHeaders.RETRY_AFTER, String.valueOf(TooManyStreamsException.RETRY_AFTER_SECONDS))
        .build();
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(InputValidationException.class)
  public ValidationErrorBag handleInputValidationExceptions(InputValidationException ex) {
    ValidationErrorBag bag = new ValidationErrorBag();
    ValidationError errors = new ValidationError();
    Map<String, ValidationContent> errorsBag = new HashMap<>();
    errorsBag.put(ex.getField(), new ValidationContent(ex.getMessage()));
    errors.setChildren(errorsBag);
    bag.setErrors(errors);
    return bag;
  }

  /**
   * Method to automatically handle a STIX Parsing error as a BAD REQUEST
   *
   * @param ex the STIX parsing exception object
   * @return Validation bag error structure
   */
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(ParsingException.class)
  public ValidationErrorBag handleInputValidationExceptions(ParsingException ex) {
    ValidationErrorBag bag = new ValidationErrorBag();
    ValidationError errors = new ValidationError();
    Map<String, ValidationContent> errorsBag = new HashMap<>();
    errorsBag.put("STIX Bundle", new ValidationContent(ex.getMessage()));
    errors.setChildren(errorsBag);
    bag.setErrors(errors);
    return bag;
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(ImportException.class)
  public ValidationErrorBag handleBadRequestExceptions(ImportException ex) {
    ValidationErrorBag bag =
        new ValidationErrorBag(HttpStatus.BAD_REQUEST.value(), ex.getMessage());
    ValidationError errors = new ValidationError();
    Map<String, ValidationContent> errorsBag = new HashMap<>();
    errorsBag.put(ex.getField(), new ValidationContent(ex.getMessage()));
    errors.setChildren(errorsBag);
    bag.setErrors(errors);
    return bag;
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(ResourceInUseException.class)
  public ViolationErrorBag handleResourceInUseExceptions(Exception ex) {
    ViolationErrorBag bag = new ViolationErrorBag();
    bag.setType(ex.getClass().getSimpleName());
    bag.setMessage(ex.getMessage());
    bag.setError("Resource still linked to other components.");
    logDataLayerRefusal(bag, ex);
    return bag;
  }

  @ExceptionHandler(FileTooBigException.class)
  public ResponseEntity<ErrorMessage> handleFileTooBigException(FileTooBigException ex) {
    ErrorMessage message = new ErrorMessage(ex.getMessage());
    log.warn(String.format("FileTooBigException: %s", ex.getMessage()), ex);
    return new ResponseEntity<>(message, HttpStatus.BAD_REQUEST);
  }

  // Matched on the cause too: Spring Data and JPA wrap the timeout in their own exceptions.
  @ExceptionHandler({
    TransactionTimedOutException.class,
    org.hibernate.TransactionException.class,
    org.hibernate.QueryTimeoutException.class
  })
  public ResponseEntity<ErrorMessage> handleTransactionTimeout(Exception ex) {
    log.error("Transaction stopped on {} {}: {}", requestMethod(), requestUri(), ex.getMessage());
    return new ResponseEntity<>(
        new ErrorMessage("The request took too long and was stopped."), HttpStatus.GATEWAY_TIMEOUT);
  }

  @ExceptionHandler(AlreadyExistingException.class)
  public ResponseEntity<ErrorMessage> handleAlreadyExistingException(AlreadyExistingException ex) {
    ErrorMessage message = new ErrorMessage(ex.getMessage());
    log.warn(String.format("AlreadyExistingException: %s", ex.getMessage()), ex);
    return new ResponseEntity<>(message, HttpStatus.BAD_REQUEST);
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(io.openaev.utils.pagination.InvalidSortPropertyException.class)
  public ResponseEntity<ErrorMessage> handleInvalidSortProperty(
      io.openaev.utils.pagination.InvalidSortPropertyException ex) {
    ErrorMessage message = new ErrorMessage(ex.getMessage());
    return new ResponseEntity<>(message, HttpStatus.BAD_REQUEST);
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<ErrorMessage> handleIllegalArgument(IllegalArgumentException ex) {
    ErrorMessage message = new ErrorMessage(ex.getMessage());
    return new ResponseEntity<>(message, HttpStatus.BAD_REQUEST);
  }

  // A translatable code in "message" and the offending keys in
  // errors.children.message.errors, which the client already knows how to read.
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(PrivilegeGrantException.class)
  public ValidationErrorBag handlePrivilegeGrantException(PrivilegeGrantException ex) {
    ValidationErrorBag bag = new ValidationErrorBag(HttpStatus.BAD_REQUEST.value(), ex.getCode());
    ValidationContent content = new ValidationContent();
    content.setErrors(ex.getDetails());
    ValidationError errors = new ValidationError();
    errors.setChildren(Map.of("message", content));
    bag.setErrors(errors);
    return bag;
  }

  // Without this handler the class-level @ResponseStatus lets Spring produce the default /error
  // body, whose "message" field is empty unless server.error.include-message=always - the frontend
  // then shows a generic "Bad request" instead of the actual reason.
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(BadRequestException.class)
  public ResponseEntity<ErrorMessage> handleBadRequestException(BadRequestException ex) {
    ErrorMessage message = new ErrorMessage(ex.getMessage());
    // Client error thrown all over the codebase: DEBUG (with the stack) keeps prod logs
    // actionable while still supporting troubleshooting.
    log.debug("BadRequestException: {}", ex.getMessage(), ex);
    return new ResponseEntity<>(message, HttpStatus.BAD_REQUEST);
  }

  // Spring also matches this handler when the exception arrives wrapped in another one.
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(ActionRefusedException.class)
  public ResponseEntity<ErrorMessage> handleActionRefusedException(ActionRefusedException ex) {
    return new ResponseEntity<>(new ErrorMessage(ex.getMessage()), HttpStatus.BAD_REQUEST);
  }

  @ExceptionHandler(UnknownEngineFieldException.class)
  public ResponseEntity<ErrorMessage> handleUnknownEngineFieldException(
      UnknownEngineFieldException ex) {
    log.debug("UnknownEngineFieldException: {}", ex.getMessage(), ex);
    return new ResponseEntity<>(new ErrorMessage(ex.getMessage()), HttpStatus.BAD_REQUEST);
  }

  // A credential resolution refused with one of the error codes,
  // so the injector can report it in the inject execution trace.
  @ExceptionHandler(CredentialResolutionException.class)
  public ResponseEntity<ErrorMessage> handleCredentialResolutionException(
      CredentialResolutionException ex) {
    return new ResponseEntity<>(
        new ErrorMessage(ex.getErrorCode().name()), ex.getErrorCode().getStatus());
  }

  // A chaining lifecycle operation refused by product decision (e.g. pausing a chained
  // simulation): a client error, not a platform failure, so it must carry its business message
  // with a 400 instead of the 500 the checked ChainingException produced. ChainingException itself
  // is deliberately NOT mapped here: it also carries internal chaining engine failures, which must
  // keep surfacing as 500.
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(ChainingOperationNotSupportedException.class)
  public ResponseEntity<ErrorMessage> handleChainingOperationNotSupportedException(
      ChainingOperationNotSupportedException ex) {
    ErrorMessage message = new ErrorMessage(ex.getMessage());
    log.debug("ChainingOperationNotSupportedException: {}", ex.getMessage(), ex);
    return new ResponseEntity<>(message, HttpStatus.BAD_REQUEST);
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(TenantSelectorRequiredException.class)
  public ResponseEntity<ErrorMessage> handleTenantSelectorRequiredException(
      TenantSelectorRequiredException ex) {
    return new ResponseEntity<>(
        new ErrorMessage(TenantSelectorRequiredException.CODE), HttpStatus.BAD_REQUEST);
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(TenantSingleScopeRequiredException.class)
  public ResponseEntity<ErrorMessage> handleTenantSingleScopeRequiredException(
      TenantSingleScopeRequiredException ex) {
    log.debug("TenantSingleScopeRequiredException: {}", ex.getMessage(), ex);
    return new ResponseEntity<>(
        new ErrorMessage(TenantSingleScopeRequiredException.CODE), HttpStatus.BAD_REQUEST);
  }

  // A client that accepts plain text only (the agent install script) cannot read the JSON body of
  // the two handlers above: it gets the same status with the code as its body.
  @ExceptionHandler(
      value = {TenantSelectorRequiredException.class, TenantSingleScopeRequiredException.class},
      produces = MediaType.TEXT_PLAIN_VALUE)
  public ResponseEntity<String> handleTenantSelectionAsPlainText(RuntimeException ex) {
    String code =
        ex instanceof TenantSingleScopeRequiredException
            ? TenantSingleScopeRequiredException.CODE
            : TenantSelectorRequiredException.CODE;
    return ResponseEntity.badRequest().contentType(MediaType.TEXT_PLAIN).body(code);
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(TenantMembershipRequiredException.class)
  public ResponseEntity<ErrorMessage> handleTenantMembershipRequiredException(
      TenantMembershipRequiredException ex) {
    return new ResponseEntity<>(
        new ErrorMessage(TenantMembershipRequiredException.CODE), HttpStatus.BAD_REQUEST);
  }

  @ResponseStatus(HttpStatus.BAD_REQUEST)
  @ExceptionHandler(TenantWriteScopeException.class)
  public ResponseEntity<ErrorMessage> handleTenantWriteScopeException(
      TenantWriteScopeException ex) {
    return new ResponseEntity<>(new ErrorMessage("TENANT_WRITE_SCOPE"), HttpStatus.BAD_REQUEST);
  }

  // -- 401 UNAUTHORIZED --

  @ResponseStatus(HttpStatus.UNAUTHORIZED)
  @ExceptionHandler(AuthenticationException.class)
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "401",
            description = "Unauthorized",
            content = @Content(schema = @Schema(implementation = ValidationErrorBag.class))),
      })
  public ValidationErrorBag handleValidationExceptions() {
    ValidationErrorBag bag =
        new ValidationErrorBag(HttpStatus.UNAUTHORIZED.value(), "AUTHENTICATION_FAILED");
    ValidationError errors = new ValidationError();
    Map<String, ValidationContent> errorsBag = new HashMap<>();
    errorsBag.put("username", new ValidationContent("Invalid user or password"));
    errors.setChildren(errorsBag);
    bag.setErrors(errors);
    return bag;
  }

  // -- 403 FORBIDDEN --

  @ResponseStatus(HttpStatus.FORBIDDEN)
  @ExceptionHandler(LicenseRestrictionException.class)
  public ValidationErrorBag handleLicenseError(LicenseRestrictionException ex) {
    ValidationErrorBag bag =
        new ValidationErrorBag(HttpStatus.FORBIDDEN.value(), "LICENSE_RESTRICTION");
    ValidationError errors = new ValidationError();
    Map<String, ValidationContent> errorsBag = new HashMap<>();
    errorsBag.put("message", new ValidationContent(ex.getMessage()));
    errors.setChildren(errorsBag);
    bag.setErrors(errors);
    return bag;
  }

  @ResponseStatus(HttpStatus.FORBIDDEN)
  @ExceptionHandler(EnterpriseEditionException.class)
  public ValidationErrorBag handleEnterpriseEditionException(EnterpriseEditionException ex) {
    ValidationErrorBag bag =
        new ValidationErrorBag(HttpStatus.FORBIDDEN.value(), "LICENSE_RESTRICTION");
    ValidationError errors = new ValidationError();
    Map<String, ValidationContent> errorsBag = new HashMap<>();
    errorsBag.put("message", new ValidationContent(ex.getMessage()));
    errors.setChildren(errorsBag);
    bag.setErrors(errors);
    return bag;
  }

  @ResponseStatus(HttpStatus.FORBIDDEN)
  @ExceptionHandler(TenantAccessDeniedException.class)
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "403",
            description = "User is not a member of the requested tenant",
            content = @Content(schema = @Schema(implementation = ResponseEntity.class))),
      })
  public ResponseEntity<?> handleTenantAccessDeniedException(
      TenantAccessDeniedException ex, WebRequest request) {
    logTenantAccessDenied(ex);
    if (isCsvExportRoute(request) && !acceptsJson(request)) {
      return tenantAccessDeniedAsPlainText();
    }
    return new ResponseEntity<>(new ErrorMessage(TENANT_ACCESS_DENIED), HttpStatus.FORBIDDEN);
  }

  // Same refusal for a client that accepts plain text only (the agent install script).
  @ExceptionHandler(
      value = TenantAccessDeniedException.class,
      produces = MediaType.TEXT_PLAIN_VALUE)
  public ResponseEntity<String> handleTenantAccessDeniedAsPlainText(
      TenantAccessDeniedException ex) {
    logTenantAccessDenied(ex);
    return tenantAccessDeniedAsPlainText();
  }

  private static ResponseEntity<String> tenantAccessDeniedAsPlainText() {
    return ResponseEntity.status(HttpStatus.FORBIDDEN)
        .contentType(MediaType.TEXT_PLAIN)
        .body(TENANT_ACCESS_DENIED);
  }

  private void logTenantAccessDenied(TenantAccessDeniedException ex) {
    log.warn(
        "TENANT_ACCESS_DENIED: {} (user={}, {} {})",
        ex.getMessage(),
        currentUser().getId(),
        requestMethod(),
        requestUri());
  }

  @ResponseStatus(HttpStatus.FORBIDDEN)
  @ExceptionHandler(TenantScopeForbiddenException.class)
  public ResponseEntity<?> handleTenantScopeForbiddenException(
      TenantScopeForbiddenException ex, WebRequest request) {
    if (isPlainCsvExportRoute(request)) {
      return answerCsvExportScopeRefusal(ex, request);
    }
    return new ResponseEntity<>(new ErrorMessage(ex.getReason()), HttpStatus.FORBIDDEN);
  }

  // Same refusal for a client that accepts plain text only (the agent install script).
  @ExceptionHandler(
      value = TenantScopeForbiddenException.class,
      produces = MediaType.TEXT_PLAIN_VALUE)
  public ResponseEntity<?> handleTenantScopeForbiddenAsPlainText(
      TenantScopeForbiddenException ex, WebRequest request) {
    return isPlainCsvExportRoute(request)
        ? answerCsvExportScopeRefusal(ex, request)
        : scopeRuleAsPlainText(ex);
  }

  // A refusal a service decides in its own code, answered without its reason, as the refusals of
  // the access control aspect, and without a body for a client that accepts no JSON.
  @ExceptionHandler(AccessForbiddenException.class)
  public ResponseEntity<?> handleAccessForbiddenException(WebRequest request) {
    if (acceptsJson(request)) {
      return ResponseEntity.status(HttpStatus.FORBIDDEN)
          .contentType(MediaType.APPLICATION_JSON)
          .body(new ErrorMessage(HttpStatus.FORBIDDEN.getReasonPhrase()));
    }
    return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
  }

  // The code the client translates: the default 403 body drops the message of a ForbiddenException.
  @ResponseStatus(HttpStatus.FORBIDDEN)
  @ExceptionHandler(MarkingAboveClearanceException.class)
  public ResponseEntity<ErrorMessage> handleMarkingAboveClearanceException(
      MarkingAboveClearanceException ex) {
    return new ResponseEntity<>(new ErrorMessage(ex.getMessage()), HttpStatus.FORBIDDEN);
  }

  // The explanation the caller reads: the default 403 body drops the message of a
  // ForbiddenException.
  @ResponseStatus(HttpStatus.FORBIDDEN)
  @ExceptionHandler(AccountNotAddableException.class)
  public ResponseEntity<ErrorMessage> handleAccountNotAddableException(
      AccountNotAddableException ex) {
    return new ResponseEntity<>(new ErrorMessage(ex.getMessage()), HttpStatus.FORBIDDEN);
  }

  // -- 500 INTERNAL_SERVER_ERROR --

  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  @ExceptionHandler(AuditLogFailureException.class)
  public ResponseEntity<ErrorMessage> handleAuditLogFailureException(AuditLogFailureException ex) {
    log.error("[AUDIT] Audit transport failure propagated to response: {}", ex.getMessage());
    return new ResponseEntity<>(
        new ErrorMessage("AUDIT_TRANSPORT_FAILURE"), HttpStatus.INTERNAL_SERVER_ERROR);
  }

  @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
  @ExceptionHandler(TenantFilteringException.class)
  public ResponseEntity<ErrorMessage> handleTenantFilteringException(TenantFilteringException ex) {
    // The inspector refused a statement it could not guarantee to filter (fail-closed). Spring
    // matches this handler even when Hibernate wraps the exception, since it walks the cause chain.
    log.warn("Tenant isolation refused a statement it cannot filter: {}", ex.getMessage());
    return new ResponseEntity<>(
        new ErrorMessage("TENANT_FILTERING_REFUSED"), HttpStatus.INTERNAL_SERVER_ERROR);
  }

  // -- 404 NOT_FOUND --

  @ResponseStatus(HttpStatus.NOT_FOUND)
  @ExceptionHandler(AccessDeniedException.class)
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "404",
            description = "Resource not found",
            content = @Content(schema = @Schema(implementation = ResponseEntity.class))),
      })
  public ResponseEntity<ErrorMessage> handleAccessDeniedExceptions() {
    // When the user does not have the appropriate access rights, return 404 Not Found.
    // This response indicates that the resource does not exist, preventing any information
    // disclosure
    // about the resource and reducing the risk of brute force attacks by not confirming its
    // existence
    return new ResponseEntity<>(
        new ErrorMessage(HttpStatus.NOT_FOUND.getReasonPhrase()), HttpStatus.NOT_FOUND);
  }

  @ExceptionHandler(ElementNotFoundException.class)
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "404",
            description = "Resource not found",
            content = @Content(schema = @Schema(implementation = ResponseEntity.class))),
      })
  public ResponseEntity<ErrorMessage> handleElementNotFoundException(ElementNotFoundException ex) {
    ErrorMessage message = new ErrorMessage("Element not found: " + ex.getMessage());
    log.warn(String.format("ElementNotFoundException: %s", ex.getMessage()), ex);
    return new ResponseEntity<>(message, HttpStatus.NOT_FOUND);
  }

  @ExceptionHandler(EntityNotFoundException.class)
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "404",
            description = "Resource not found",
            content = @Content(schema = @Schema(implementation = ResponseEntity.class))),
      })
  public ResponseEntity<ErrorMessage> handleEntityNotFoundException(EntityNotFoundException ex) {
    ErrorMessage message = new ErrorMessage("Element not found: " + ex.getMessage());
    log.warn(String.format("EntityNotFoundException: %s", ex.getMessage()), ex);
    return new ResponseEntity<>(message, HttpStatus.NOT_FOUND);
  }

  // -- 409 CONFLICT --

  @ResponseStatus(HttpStatus.CONFLICT)
  @ExceptionHandler({DataIntegrityViolationException.class, LockAcquisitionException.class})
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "409",
            description = "Conflict",
            content = @Content(schema = @Schema(implementation = ViolationErrorBag.class))),
      })
  public ViolationErrorBag handleIntegrityException(Exception e) {
    ViolationErrorBag errorBag = new ViolationErrorBag();
    if (e instanceof DataIntegrityViolationException) {
      errorBag.setType(
          e.getCause() instanceof ConstraintViolationException
              ? ConstraintViolationException.class.getSimpleName()
              : DataIntegrityViolationException.class.getSimpleName());
      errorBag.setMessage("Database integrity violation");
      errorBag.setError("The request conflicts with stored data.");
    } else if (e instanceof LockAcquisitionException) {
      errorBag.setType(LockAcquisitionException.class.getSimpleName());
      errorBag.setMessage("Resource is locked");
      errorBag.setError("Another request holds this resource.");
    }
    logDataLayerRefusal(errorBag, e);
    return errorBag;
  }

  // The statement, the values and the lock key of the exception go to the debug log only.
  private static void logDataLayerRefusal(ViolationErrorBag bag, Exception ex) {
    log.warn("{} on {} {}", bag.getType(), requestMethod(), requestUri());
    log.debug("{} on {} {}", bag.getType(), requestMethod(), requestUri(), ex);
  }

  @ExceptionHandler(ConflictException.class)
  public ResponseEntity<ErrorMessage> handleConflictException(ConflictException ex) {
    log.debug("ConflictException: {}", ex.getReason(), ex);
    return new ResponseEntity<>(new ErrorMessage(ex.getReason()), HttpStatus.CONFLICT);
  }

  // -- 415 UNSUPPORTED_MEDIA_TYPE --

  @ExceptionHandler(UnsupportedMediaTypeException.class)
  public ResponseEntity<ErrorMessage> handleUnsupportedMediaTypeException(
      UnsupportedMediaTypeException ex) {
    ErrorMessage message = new ErrorMessage(ex.getMessage());
    log.warn(String.format("UnsupportedMediaTypeException: %s", ex.getMessage()), ex);
    return new ResponseEntity<>(message, HttpStatus.UNSUPPORTED_MEDIA_TYPE);
  }

  // -- 422 UNPROCESSABLE_ENTITY --

  @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
  @ExceptionHandler(UnprocessableContentException.class)
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "422",
            description = "Unprocessable Content",
            content = @Content(schema = @Schema(implementation = ResponseEntity.class)))
      })
  ResponseEntity<ErrorMessage> handleUnprocessableException(UnprocessableContentException ex) {
    String errorMessage =
        ex.getMessage() != null && !ex.getMessage().isEmpty()
            ? ex.getMessage()
            : HttpStatus.UNPROCESSABLE_ENTITY.getReasonPhrase();
    return new ResponseEntity<>(new ErrorMessage(errorMessage), HttpStatus.UNPROCESSABLE_ENTITY);
  }

  @ResponseStatus(HttpStatus.UNAUTHORIZED)
  @ExceptionHandler(AuthenticationError.class)
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "401",
            description = "Unauthorized",
            content = @Content(schema = @Schema(implementation = ResponseEntity.class)))
      })
  ResponseEntity<ErrorMessage> handleAuthenticationError(AuthenticationError ex) {
    String errorMessage =
        ex.getMessage() != null && !ex.getMessage().isEmpty()
            ? ex.getMessage()
            : HttpStatus.UNAUTHORIZED.getReasonPhrase();
    return new ResponseEntity<>(new ErrorMessage(errorMessage), HttpStatus.UNAUTHORIZED);
  }

  // --- Open channel access
  public User impersonateUser(UserRepository userRepository, Optional<String> userId)
      throws AuthenticationError {
    if (ANONYMOUS.equals(currentUser().getId())) {
      if (userId.isEmpty()) {
        throw new AuthenticationError("User must be logged or dynamic player is required");
      }
      return userRepository
          .findById(userId.get())
          .orElseThrow(() -> new ElementNotFoundException("User not found"));
    }
    return userRepository
        .findById(currentUser().getId())
        .orElseThrow(() -> new ElementNotFoundException("Current user not found"));
  }

  protected void validateUUID(final String id) throws InputValidationException {
    try {
      UUID.fromString(id);
    } catch (IllegalArgumentException e) {
      throw new InputValidationException("id", "The ID is not a valid UUID: " + id);
    }
  }

  /**
   * Adds the RSA/SHA-256 signature of a local classpath binary to the response headers, read from
   * its adjacent {@code .sig} file (base64). Forwarded as is: clients verify it against the keys
   * they embed. Does nothing when no signature file is shipped.
   */
  protected void addLocalSignatureHeader(HttpHeaders headers, String resourcePath)
      throws IOException {
    try (InputStream in = getClass().getResourceAsStream(resourcePath + ".sig")) {
      if (in != null) {
        addSignatureHeader(headers, in);
      }
    }
  }

  /**
   * Adds the RSA/SHA-256 signature of a JFrog binary to the response headers, read from the {@code
   * .sig} file (base64) the release promotion publishes next to it. Forwarded as is: clients verify
   * it against the keys they embed. Does nothing when no signature is published.
   */
  protected void addRepositorySignatureHeader(
      HttpHeaders headers, String resourcePath, String filename) throws IOException {
    try (InputStream in = validateJFrogUri(resourcePath, filename + ".sig").toURL().openStream()) {
      addSignatureHeader(headers, in);
    } catch (FileNotFoundException e) {
      log.warn("No signature published for {}{}", resourcePath, filename);
    }
  }

  private static void addSignatureHeader(HttpHeaders headers, InputStream in) throws IOException {
    String signature = new String(in.readAllBytes(), StandardCharsets.US_ASCII).trim();
    if (!signature.isEmpty()) {
      headers.add(SIGNATURE_HEADER, signature);
    }
  }

  /**
   * Adds the release version of a served binary to the response headers: the installer scripts
   * record it and refuse to upgrade to an older one. Left out unless it is a plain numeric release,
   * because the scripts skip the check when the header is missing, while a value they cannot
   * compare, such as {@code latest} or a build label, would make them refuse every later upgrade.
   */
  protected void addReleaseVersionHeader(HttpHeaders headers, String version) {
    if (version != null && COMPARABLE_RELEASE_VERSION.matcher(version).matches()) {
      headers.add(VERSION_HEADER, version);
    }
  }

  // -- UTILS --

  private static final String CHARSET_PARAMETER = "charset";

  // The RFC 7230 token characters that are not an ASCII letter or digit.
  private static final String TOKEN_SYMBOLS = "!#$%&'*+.^_`|~-";

  // A tenant route names one tenant, so only this route has a scope that some tenants refuse.
  private static final String PLAIN_CSV_EXPORT_ROUTE =
      MapperApi.MAPPER_URI + MapperApi.EXPORT_CSV_URI;

  // Every route that writes a CSV file, with or without the tenant in its path.
  private static final Set<String> CSV_EXPORT_ROUTES =
      Set.of(
          PLAIN_CSV_EXPORT_ROUTE,
          MapperApi.TENANT_MAPPER_URI + MapperApi.EXPORT_CSV_URI,
          ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL + ThreatArsenalApiExporter.EXPORT_CSV_URI);

  private static boolean isPlainCsvExportRoute(WebRequest request) {
    return PLAIN_CSV_EXPORT_ROUTE.equals(matchedRoute(request));
  }

  private static boolean isCsvExportRoute(WebRequest request) {
    return CSV_EXPORT_ROUTES.contains(matchedRoute(request));
  }

  private static Object matchedRoute(WebRequest request) {
    return request.getAttribute(
        HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
  }

  // The scope rule in JSON for a client that accepts it, and as plain text for the others.
  private static ResponseEntity<?> answerCsvExportScopeRefusal(
      TenantScopeForbiddenException ex, WebRequest request) {
    if (acceptsJson(request)) {
      return ResponseEntity.status(HttpStatus.FORBIDDEN)
          .contentType(MediaType.APPLICATION_JSON)
          .body(new ErrorMessage(ex.getReason()));
    }
    return scopeRuleAsPlainText(ex);
  }

  private static ResponseEntity<String> scopeRuleAsPlainText(TenantScopeForbiddenException ex) {
    return ResponseEntity.status(HttpStatus.FORBIDDEN)
        .contentType(MediaType.TEXT_PLAIN)
        .body(ex.getReason());
  }

  /**
   * Whether the {@code Accept} fields of the request allow a JSON body. All fields are read
   * together. Among the ranges that include the plain {@code application/json} answer, the most
   * specific ones decide, with the highest quality among them: no header, a wildcard and a
   * malformed header do, {@code application/json;q=0} does not. A {@code charset} parameter whose
   * value is a token, or a quoted token, is ignored; any other {@code charset} parameter makes the
   * header malformed. A range with another parameter, such as {@code profile}, or a suffix range,
   * such as {@code application/*+json}, does not include that answer.
   */
  private static boolean acceptsJson(WebRequest request) {
    String[] fields = request.getHeaderValues(HttpHeaders.ACCEPT);
    List<Optional<String>> parsed =
        fields == null
            ? List.of()
            : Arrays.stream(fields).map(RestBehavior::withoutCharset).toList();
    if (parsed.stream().anyMatch(Optional::isEmpty)) {
      return true;
    }
    try {
      List<MediaType> accepted =
          MediaType.parseMediaTypes(parsed.stream().map(Optional::get).toList());
      if (accepted.isEmpty()) {
        return true;
      }
      return accepted.stream()
          .filter(RestBehavior::matchesPlainJson)
          .min(
              Comparator.comparingInt(RestBehavior::wildcardCount)
                  .thenComparing(MediaType::getQualityValue, Comparator.reverseOrder()))
          .map(type -> type.getQualityValue() > 0)
          .orElse(false);
    } catch (InvalidMediaTypeException e) {
      return true;
    }
  }

  // One pass over the field, with no recursion: the ranges and parameters are split outside quoted
  // strings. A token charset is dropped (JSON has none, RFC 8259); any other charset parameter
  // makes the field malformed: empty.
  private static Optional<String> withoutCharset(String field) {
    StringBuilder kept = new StringBuilder(field.length());
    char delimiter = 0;
    int start = 0;
    boolean quoted = false;
    boolean escaped = false;
    for (int i = 0; i < field.length(); i++) {
      char c = field.charAt(i);
      if (escaped) {
        escaped = false;
      } else if (quoted) {
        escaped = c == '\\';
        quoted = c != '"';
      } else if (c == '"') {
        quoted = true;
      } else if (c == ';' || c == ',') {
        if (!appendSegment(kept, delimiter, field.substring(start, i))) {
          return Optional.empty();
        }
        delimiter = c;
        start = i + 1;
      }
    }
    return appendSegment(kept, delimiter, field.substring(start))
        ? Optional.of(kept.toString())
        : Optional.empty();
  }

  // False for a charset parameter that is not a token; a token one is left out of the result.
  private static boolean appendSegment(StringBuilder kept, char delimiter, String segment) {
    int equals = segment.indexOf('=');
    String name = (equals < 0 ? segment : segment.substring(0, equals)).trim();
    if (delimiter == ';' && CHARSET_PARAMETER.equalsIgnoreCase(name)) {
      return equals >= 0 && isTokenValue(segment.substring(equals + 1).trim());
    }
    if (delimiter != 0) {
      kept.append(delimiter);
    }
    kept.append(segment);
    return true;
  }

  // A non-empty token, bare, or quoted with a backslash allowed before a token character.
  private static boolean isTokenValue(String value) {
    boolean quoted = value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"");
    String content = quoted ? value.substring(1, value.length() - 1) : value;
    int length = 0;
    boolean escaped = false;
    for (char c : content.toCharArray()) {
      if (quoted && c == '\\' && !escaped) {
        escaped = true;
      } else if (isTokenChar(c)) {
        escaped = false;
        length++;
      } else {
        return false;
      }
    }
    return length > 0 && !escaped;
  }

  private static boolean isTokenChar(char c) {
    return (c >= '0' && c <= '9')
        || (c >= 'a' && c <= 'z')
        || (c >= 'A' && c <= 'Z')
        || TOKEN_SYMBOLS.indexOf(c) >= 0;
  }

  private static boolean matchesPlainJson(MediaType range) {
    return range.includes(MediaType.APPLICATION_JSON)
        && range.getParameters().keySet().stream().allMatch("q"::equalsIgnoreCase);
  }

  // The more wildcards a range has, the less specific it is: application/json, application/*, */*.
  private static int wildcardCount(MediaType range) {
    return (range.isWildcardType() ? 1 : 0) + (range.isWildcardSubtype() ? 1 : 0);
  }

  /** Current request method, or {@code ?} when called outside a servlet request. */
  private static String requestMethod() {
    return RequestContextHolder.getRequestAttributes()
            instanceof ServletRequestAttributes attributes
        ? attributes.getRequest().getMethod()
        : "?";
  }

  /** Current request URI, or {@code ?} when called outside a servlet request. */
  private static String requestUri() {
    return RequestContextHolder.getRequestAttributes()
            instanceof ServletRequestAttributes attributes
        ? attributes.getRequest().getRequestURI()
        : "?";
  }

  /**
   * Hydrates, inside the scoped transaction, the lazy {@code user_teams}, {@code user_tags} and
   * {@code user_organization} associations every endpoint returning a raw {@link User} serializes.
   * They are loaded after the controller returns, through open-in-view, where the tenant scope is
   * already gone: a lazy load at that point runs unscoped and fails closed, so the array comes back
   * empty although the memberships exist.
   */
  protected static User hydrateUserForResponse(User user) {
    Hibernate.initialize(user.getTeams());
    Hibernate.initialize(user.getTags());
    user.loadOrganizations();
    return user;
  }
}
