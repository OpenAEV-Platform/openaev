package io.openaev.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.EvaluationResult;
import io.openaev.architecture.fixture.OpenTenantRouteFixtures;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Proves the rules of {@link OpenTenantRouteTxCtxArchTest} select and flag the right handlers. */
@DisplayName("Open tenant route rules: an open handler under the tenant prefix takes a TxCtx")
class OpenTenantRouteTxCtxRulesTest {

  private static final JavaClasses FIXTURES =
      new ClassFileImporter()
          .importClasses(
              OpenTenantRouteFixtures.PrefixedByTheClass.class,
              OpenTenantRouteFixtures.NotPrefixed.class,
              OpenTenantRouteFixtures.PrefixedByTheMethod.class);

  @Test
  @DisplayName("given the fixtures, should select the open handlers mapped under the prefix only")
  void given_fixtures_should_selectTheOpenHandlersUnderThePrefixOnly() {
    // Act
    List<String> selected =
        FIXTURES.stream()
            .flatMap(javaClass -> javaClass.getMethods().stream())
            .filter(OpenTenantRouteTxCtxRules::isOpenHandlerUnderTheTenantPrefix)
            .map(JavaMethod::getName)
            .sorted()
            .toList();

    // Assert
    assertThat(selected)
        .containsExactly("openOnTwoRoutesWithNoScope", "openWithAScope", "openWithNoScope");
  }

  @Test
  @DisplayName("given the fixtures, should flag the selected handlers with no TxCtx only")
  void given_fixtures_should_flagTheSelectedHandlersWithNoTxCtxOnly() {
    // Act
    EvaluationResult result =
        methods()
            .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
            .should(OpenTenantRouteTxCtxRules.declareATxCtx(Set.of()))
            .evaluate(FIXTURES);

    // Assert
    assertThat(result.getFailureReport().getDetails())
        .hasSize(2)
        .anyMatch(detail -> detail.contains("PrefixedByTheClass#openWithNoScope"))
        .anyMatch(detail -> detail.contains("PrefixedByTheMethod#openOnTwoRoutesWithNoScope"));
  }

  @Test
  @DisplayName("given a named exception, should accept it and flag it once it declares a TxCtx")
  void given_aNamedException_should_acceptItAndFlagItOnceItDeclaresATxCtx() {
    // Act
    EvaluationResult accepted =
        methods()
            .that(OpenTenantRouteTxCtxRules.openHandlersUnderTheTenantPrefix())
            .should(
                OpenTenantRouteTxCtxRules.declareATxCtx(
                    Set.of(
                        "PrefixedByTheClass#openWithNoScope",
                        "PrefixedByTheMethod#openOnTwoRoutesWithNoScope")))
            .evaluate(FIXTURES);
    EvaluationResult stale =
        methods()
            .that(
                OpenTenantRouteTxCtxRules.namedExceptions(
                    Set.of("PrefixedByTheClass#openWithAScope")))
            .should(OpenTenantRouteTxCtxRules.stillNeedTheException())
            .evaluate(FIXTURES);

    // Assert
    assertThat(accepted.hasViolation()).isFalse();
    assertThat(stale.hasViolation()).isTrue();
  }
}
