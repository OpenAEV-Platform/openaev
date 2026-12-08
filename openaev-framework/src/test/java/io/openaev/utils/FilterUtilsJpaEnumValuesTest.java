package io.openaev.utils;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.database.model.ContractOutputType;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("FilterUtilsJpa values of a filter on an enum column")
class FilterUtilsJpaEnumValuesTest {

  @Test
  @DisplayName("Should map a JSON value to the stored constant name (#10415)")
  void given_jsonValueDifferentFromName_should_returnConstantName() {
    assertThat(FilterUtilsJpa.toEnumConstantNames(ContractOutputType.class, List.of("portscan")))
        .containsExactly("PortsScan");
    assertThat(
            FilterUtilsJpa.toEnumConstantNames(
                ContractOutputType.class, List.of("password_policy", "action_output")))
        .containsExactly("PasswordPolicy", "ActionOutput");
  }

  @Test
  @DisplayName("Should keep a constant name, whatever its case")
  void given_constantName_should_returnConstantName() {
    assertThat(
            FilterUtilsJpa.toEnumConstantNames(
                ContractOutputType.class, List.of("PortsScan", "cve", "IPV4")))
        .containsExactly("PortsScan", "CVE", "IPv4");
  }

  @Test
  @DisplayName("Should keep a value no constant matches, and leave a non-enum type untouched")
  void given_partialValueOrNonEnumType_should_keepValues() {
    assertThat(FilterUtilsJpa.toEnumConstantNames(ContractOutputType.class, List.of("port")))
        .containsExactly("Port");
    assertThat(FilterUtilsJpa.toEnumConstantNames(ContractOutputType.class, List.of("scan")))
        .containsExactly("scan");
    assertThat(FilterUtilsJpa.toEnumConstantNames(String.class, List.of("portscan")))
        .containsExactly("portscan");
    assertThat(FilterUtilsJpa.toEnumConstantNames(Instant.class, List.of())).isEmpty();
  }
}
