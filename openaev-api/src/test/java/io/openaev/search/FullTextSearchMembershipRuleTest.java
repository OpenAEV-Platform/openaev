package io.openaev.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("Rule of membership of a searchable class in a tenant")
class FullTextSearchMembershipRuleTest {

  // The API cannot reach this case: every registered searchable class has a rule.
  @Nested
  @DisplayName("A class registered without a scope")
  class WithoutScope {

    @Test
    @DisplayName("given a class with neither a tenant column nor a membership rule, should be null")
    void given_classWithoutScopeRule_should_beNull() {
      // Arrange
      SearchableClass<Tenant> searchable =
          new SearchableClass<>(Tenant.class, null, Capability.BYPASS, "name", null);

      // Act
      SearchScope<Tenant> scope = searchable.scope();

      // Assert
      assertThat(scope).isNull();
    }
  }
}
