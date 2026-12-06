package io.openaev.lab;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("VM name of a lab run, from its atomic testing")
class LabRunServiceVmNameTest {

  @ParameterizedTest(name = "\"{0}\" -> {1}")
  @CsvSource(
      delimiter = '|',
      value = {
        "[dry-run] ECHO HOSTNAME | echo-hostname",
        "[dry-run] [dry-run] Echo hostname | echo-hostname",
        "[lab] Nmap - SYN Scan | nmap-syn-scan",
        "Kerberoasting: sql_svc (domain) | kerberoasting-sql-sv",
        "!!! | atomic-testing"
      })
  @DisplayName(
      "Lowercase letters, digits and dashes, without the copy marks, 20 characters at most")
  void given_aTitle_should_giveAShortHostnameSafeName(String title, String name) {
    // Act & Assert
    assertThat(LabRunService.nameOf(title)).isEqualTo(name);
  }
}
