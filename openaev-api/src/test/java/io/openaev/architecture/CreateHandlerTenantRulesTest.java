package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.EvaluationResult;
import io.openaev.architecture.CreateHandlerTenantRules.Category;
import io.openaev.architecture.CreateHandlerTenantRules.Entry;
import io.openaev.architecture.fixture.CreateHandlerTenantFixtures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Proves the create handler rules select the POST handlers that create a tenant row, accept the
 * ones that resolve the write tenant, and flag the others. {@link CreateHandlerTenantArchTest} runs
 * them over production.
 */
@DisplayName("Create handler rules: a created row takes its tenant from the write scope")
class CreateHandlerTenantRulesTest {

  private static final JavaClasses FIXTURE_CLASSES =
      new ClassFileImporter()
          .importClasses(
              CreateHandlerTenantFixtures.class,
              CreateHandlerTenantFixtures.TenantWriteHelper.class,
              CreateHandlerTenantFixtures.TenantWriter.class,
              CreateHandlerTenantFixtures.TenantWriterImpl.class);

  private static final Map<String, Entry> CATALOG =
      Map.of(
          "CreateHandlerTenantFixtures#createsAndIsCatalogued",
          new Entry(Category.PARENT_ROW, "the parent", "SomeTest"),
          "CreateHandlerTenantFixtures#isCataloguedAndCreatesNothing",
          new Entry(Category.NOT_A_CREATE, "a lookup", null),
          "CreateHandlerTenantFixtures#resolvesAndStamps",
          new Entry(Category.PARENT_ROW, "listed although it resolves the tenant", null),
          "CreateHandlerTenantFixtures#resolvesWithASelectorByDesign",
          new Entry(Category.SELECTOR_BY_DESIGN, "a documented fallback", null),
          "CreateHandlerTenantFixtures#selectorByDesignThatResolvesNothing",
          new Entry(Category.SELECTOR_BY_DESIGN, "listed although it resolves nothing", null),
          "CreateHandlerTenantFixtures#byDesignWithoutSelector",
          new Entry(Category.SELECTOR_BY_DESIGN, "listed although it has no selector", null));

  private static List<String> details(EvaluationResult result) {
    return result.getFailureReport().getDetails().stream().toList();
  }

  @Nested
  @DisplayName("Selection")
  class Selection {

    @Test
    @DisplayName("given the fixtures, should select the POST handlers and nothing else")
    void given_fixtures_should_selectPostHandlersOnly() {
      // Act
      List<String> selected =
          FIXTURE_CLASSES.stream()
              .flatMap(javaClass -> javaClass.getMethods().stream())
              .filter(CreateHandlerTenantRules::isPostHandler)
              .map(method -> method.getName())
              .toList();

      // Assert: a PUT and a GET that create a row are outside the rules, a named blind spot
      assertThat(selected)
          .contains("resolvesAndStamps", "stampsTheDefaultTenant", "readsOnly")
          .doesNotContain("putCreatesWithoutResolving", "getCreatesWithoutResolving");
    }
  }

  @Nested
  @DisplayName("Source rule")
  class SourceRule {

    @Test
    @DisplayName(
        "given handlers that create a row, should flag exactly those that never resolve the tenant")
    void given_createsWithoutSource_should_flagExactlyThose() {
      // Act
      EvaluationResult result =
          methods()
              .that(CreateHandlerTenantRules.postHandlers())
              .should(CreateHandlerTenantRules.takeTheTenantFromTheWriteScope(CATALOG))
              .evaluate(FIXTURE_CLASSES);

      // Assert: resolving directly, in a helper, behind an interface or in a method reference
      // passes; stamping a constant and copying by reflection fail; a catalogued handler passes,
      // and a catalogued handler that resolves the tenant or creates nothing is a stale entry
      List<String> details = details(result);
      assertThat(details)
          .anyMatch(d -> d.contains("#stampsTheDefaultTenant creates a tenant row"))
          .anyMatch(d -> d.contains("#copiesAnOriginByReflection creates a tenant row"))
          .anyMatch(
              d -> d.contains("#resolvesAndStamps is in the catalog but now resolves the write"))
          .anyMatch(
              d -> d.contains("#isCataloguedAndCreatesNothing is in the catalog but creates no"))
          .noneMatch(d -> d.contains("#resolvesInAHelper"))
          .noneMatch(d -> d.contains("#resolvesBehindAnInterface"))
          .noneMatch(d -> d.contains("#resolvesInAMethodReference"))
          .noneMatch(d -> d.contains("#createsAndIsCatalogued"))
          .noneMatch(d -> d.contains("#readsOnly"))
          .noneMatch(d -> d.contains("#putCreatesWithoutResolving"));
      assertThat(details).hasSize(4);
    }
  }

  @Nested
  @DisplayName("Default tenant rule")
  class DefaultTenantRule {

    @Test
    @DisplayName(
        "given handlers that resolve the tenant, should flag the selector that is not by design")
    void given_selectorOnAResolvingHandler_should_flagIt() {
      // Act
      EvaluationResult result =
          methods()
              .that(CreateHandlerTenantRules.postHandlers())
              .should(CreateHandlerTenantRules.refuseTheDefaultTenantFallback(CATALOG))
              .evaluate(FIXTURE_CLASSES);

      // Assert
      List<String> details = details(result);
      assertThat(details)
          .anyMatch(d -> d.contains("#resolvesWithASelector resolves a write tenant and carries"))
          .anyMatch(
              d ->
                  d.contains(
                      "#selectorByDesignThatResolvesNothing is catalogued as SELECTOR_BY_DESIGN"
                          + " but resolves no write tenant"))
          .anyMatch(
              d ->
                  d.contains(
                      "#byDesignWithoutSelector is catalogued as SELECTOR_BY_DESIGN but has no"
                          + " selector"))
          .noneMatch(d -> d.contains("#resolvesWithASelectorByDesign"))
          .noneMatch(d -> d.contains("#selectorWithoutResolvingIsFine"))
          .noneMatch(d -> d.contains("#resolvesAndStamps"));
      assertThat(details).hasSize(3);
    }
  }

  @Nested
  @DisplayName("Catalog")
  class CatalogEntries {

    @Test
    @DisplayName("given the catalog, should name an existing pinning test for every row it writes")
    void given_catalog_should_pinEveryEntryThatWritesRows() throws IOException {
      // Arrange
      Set<String> testClasses;
      try (Stream<Path> files = Files.walk(Path.of("src/test/java"))) {
        testClasses =
            files
                .map(path -> path.getFileName().toString())
                .filter(name -> name.endsWith(".java"))
                .map(name -> name.substring(0, name.length() - ".java".length()))
                .collect(Collectors.toSet());
      }

      // Act
      List<String> withoutPin =
          CreateHandlerTenantCatalog.ENTRIES.entrySet().stream()
              .filter(entry -> writesRows(entry.getValue().category()))
              .filter(
                  entry ->
                      entry.getValue().pinnedBy() == null
                          || !testClasses.contains(entry.getValue().pinnedBy()))
              .map(Map.Entry::getKey)
              .sorted()
              .toList();

      // Assert: the handlers without a pin are exactly the frozen list, whose size is fixed so
      // that pinning one forces the list down in the same change
      assertThat(withoutPin)
          .containsExactlyInAnyOrderElementsOf(CreateHandlerTenantCatalog.UNPINNED);
      assertThat(CreateHandlerTenantCatalog.UNPINNED).hasSize(5);
    }

    private boolean writesRows(Category category) {
      return category == Category.PARENT_ROW
          || category == Category.RUN_ROW
          || category == Category.HOSTED_PAGE;
    }
  }
}
