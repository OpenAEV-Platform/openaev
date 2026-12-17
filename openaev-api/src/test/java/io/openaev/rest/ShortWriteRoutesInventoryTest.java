package io.openaev.rest;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;
import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.config.RequireTenantSelector;
import io.openaev.context.TxCtx;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * A write route that names no tenant in its path has a request scope of every tenant of its caller
 * unless it says otherwise. A write of a row with no tenant column publishes a live update that
 * carries the one tenant of the scope, so such a route selects one tenant
 * ({@code @RequireTenantSelector(singleTenant = true)} on its {@code TxCtx}) or is listed, with its
 * reason, in {@code short-write-route-exemptions.txt}.
 *
 * <p>Denominator: every public method of a {@code @RestController} of {@code io.openaev} with a
 * POST, PUT, PATCH or DELETE mapping and at least one full path (class path plus method path) that
 * does not start with the tenant prefix. Whether a handler writes a row with no tenant column is
 * not computed: the list holds every handler that does not select one tenant, so a new handler is
 * refused until it selects one or is listed with a reason. What the scan cannot see: a controller
 * outside {@code io.openaev}, a route mapped by a router function, and a handler a class inherits.
 *
 * <p>The list only shrinks: its size is frozen, so removing a line forces the constant down in the
 * same change, and a line whose handler selects one tenant is refused as stale.
 */
@DisplayName("Short write routes select one tenant or are listed with a reason")
class ShortWriteRoutesInventoryTest {

  private static final String EXEMPTIONS_FILE = "short-write-route-exemptions.txt";
  private static final int EXEMPTIONS_SIZE = 502;

  /** The most lines each reason may hold: lower a cap with the line you remove, never raise it. */
  private static final Map<String, Integer> REASON_CAPS =
      Map.of(
          "names-its-tenant", 81,
          "read-through-post", 74,
          "inject-and-status", 38,
          "inject-and-callbacks", 10,
          "legacy-launch", 1,
          "platform-level", 21,
          "known-gap", 13,
          "not-reviewed", 264);

  private static final Set<RequestMethod> WRITES =
      Set.of(RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE);

  /** A short write handler: its key and whether its context selects one tenant. */
  private record Handler(String key, boolean selectsOneTenant) {}

  @Nested
  @DisplayName("Handlers")
  class Handlers {

    @Test
    @DisplayName("given the scan, should find the handlers that select one tenant")
    void given_scan_should_findHandlersThatSelectOneTenant() {
      // Arrange
      List<Handler> handlers = shortWriteHandlers();

      // Act
      Set<String> selecting =
          handlers.stream()
              .filter(Handler::selectsOneTenant)
              .map(Handler::key)
              .collect(Collectors.toSet());

      // Assert
      assertThat(handlers.size()).as("the short write handlers found").isGreaterThan(300);
      assertThat(selecting)
          .contains(
              "io.openaev.rest.objective.ExerciseObjectiveApi#createObjective",
              "io.openaev.rest.lessons_template.LessonsTemplateApi#deleteLessonsTemplateQuestion",
              "io.openaev.rest.expectation.ExpectationApi#updateInjectExpectation");
    }

    @Test
    @DisplayName("given every short write handler, should select one tenant or be listed")
    void given_shortWriteHandler_should_selectOneTenantOrBeListed() throws IOException {
      // Arrange
      Set<String> listed = exemptions().keySet();

      // Act
      Set<String> unlisted =
          shortWriteHandlers().stream()
              .filter(handler -> !handler.selectsOneTenant())
              .map(Handler::key)
              .filter(key -> !listed.contains(key))
              .collect(Collectors.toCollection(TreeSet::new));

      // Assert
      assertThat(unlisted)
          .as(
              "short write handlers that neither select one tenant on their TxCtx nor are listed"
                  + " in "
                  + EXEMPTIONS_FILE)
          .isEmpty();
    }
  }

  @Nested
  @DisplayName("Exemptions")
  class Exemptions {

    @Test
    @DisplayName("given the list, should name only handlers that do not select one tenant")
    void given_list_should_nameOnlyHandlersThatDoNotSelectOneTenant() throws IOException {
      // Arrange
      Map<String, Boolean> needing = new LinkedHashMap<>();
      shortWriteHandlers()
          .forEach(
              handler ->
                  needing.merge(handler.key(), !handler.selectsOneTenant(), Boolean::logicalOr));

      // Act
      List<String> stale =
          exemptions().keySet().stream()
              .filter(key -> !Boolean.TRUE.equals(needing.get(key)))
              .toList();

      // Assert
      assertThat(stale).as("listed handlers that are gone or select one tenant").isEmpty();
    }

    @Test
    @DisplayName("given the list, should freeze its size and give each line a reason")
    void given_list_should_freezeItsSizeAndGiveEachLineAReason() throws IOException {
      // Arrange
      Map<String, String> listed = exemptions();

      // Act
      List<String> withoutReason =
          listed.entrySet().stream()
              .filter(entry -> entry.getValue().isBlank())
              .map(Map.Entry::getKey)
              .toList();

      // Assert
      assertThat(withoutReason).isEmpty();
      assertThat(listed).hasSize(EXEMPTIONS_SIZE);
    }

    @Test
    @DisplayName("given the list, should give each line a known reason within its cap")
    void given_list_should_giveEachLineAKnownReasonWithinItsCap() throws IOException {
      // Arrange
      Map<String, String> listed = exemptions();

      // Act
      Map<String, Long> linesPerReason =
          listed.values().stream()
              .collect(
                  Collectors.groupingBy(
                      reason -> reason.split(":", 2)[0].trim(), Collectors.counting()));

      // Assert
      assertThat(REASON_CAPS.keySet()).containsAll(linesPerReason.keySet());
      linesPerReason.forEach(
          (code, count) ->
              assertThat(count)
                  .as("lines with reason %s", code)
                  .isLessThanOrEqualTo(REASON_CAPS.get(code).longValue()));
    }
  }

  private static List<Handler> shortWriteHandlers() {
    List<Handler> handlers = new ArrayList<>();
    for (Class<?> controller : controllers()) {
      Set<String> classPaths =
          paths(AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class));
      for (Method method : controller.getDeclaredMethods()) {
        RequestMapping mapping =
            AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        if (mapping == null || !isWrite(mapping) || !isShort(classPaths, paths(mapping))) {
          continue;
        }
        handlers.add(
            new Handler(controller.getName() + "#" + method.getName(), selectsOneTenant(method)));
      }
    }
    return handlers;
  }

  private static boolean isWrite(RequestMapping mapping) {
    return Arrays.stream(mapping.method()).anyMatch(WRITES::contains);
  }

  private static Set<String> paths(RequestMapping mapping) {
    Set<String> paths = new TreeSet<>();
    if (mapping != null) {
      paths.addAll(Arrays.asList(mapping.path()));
    }
    return paths.isEmpty() ? Set.of("") : paths;
  }

  private static boolean isShort(Set<String> classPaths, Set<String> methodPaths) {
    return classPaths.stream()
        .anyMatch(
            classPath ->
                methodPaths.stream()
                    .anyMatch(path -> !(classPath + path).startsWith(TENANT_PREFIX)));
  }

  /** A handler selects one tenant when its TxCtx says so: a handler with no TxCtx does not. */
  private static boolean selectsOneTenant(Method method) {
    return Arrays.stream(method.getParameters())
        .filter(parameter -> TxCtx.class.equals(parameter.getType()))
        .map(parameter -> parameter.getAnnotation(RequireTenantSelector.class))
        .anyMatch(annotation -> annotation != null && annotation.singleTenant());
  }

  private static List<Class<?>> controllers() {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
    return scanner.findCandidateComponents("io.openaev").stream()
        .<Class<?>>map(
            definition -> {
              try {
                return Class.forName(definition.getBeanClassName());
              } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
              }
            })
        .filter(controller -> !isTestClass(controller))
        .toList();
  }

  private static boolean isTestClass(Class<?> controller) {
    return controller
        .getProtectionDomain()
        .getCodeSource()
        .getLocation()
        .getPath()
        .contains("test-classes");
  }

  /** Listed handlers with their reason: {@code fully.qualified.Class#method | reason}. */
  private static Map<String, String> exemptions() throws IOException {
    Map<String, String> listed = new LinkedHashMap<>();
    try (InputStream stream = new ClassPathResource(EXEMPTIONS_FILE).getInputStream()) {
      for (String line : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
          continue;
        }
        String[] parts = trimmed.split("\\|", 2);
        listed.put(parts[0].trim(), parts.length > 1 ? parts[1].trim() : "");
      }
    }
    return listed;
  }
}
