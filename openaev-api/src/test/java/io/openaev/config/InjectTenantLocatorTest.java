package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.openaev.annotation.AllowRawJdbc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * {@link InjectTenantLocator} bypasses the statement inspector to read an inject's tenant before
 * the request scope exists (#10371). The exemption is legitimate only while it stays one
 * primary-key-addressed SELECT of the inject's own {@code tenant_id} with a single JDBC call site;
 * widening either fails the build and forces the security conversation again.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("the inject-tenant locator stays a pinned, read-only scope-bootstrap read")
class InjectTenantLocatorTest {

  private static final Path SOURCE =
      Path.of("src/main/java/io/openaev/config/InjectTenantLocator.java");

  @Mock private JdbcTemplate jdbcTemplate;
  @InjectMocks private InjectTenantLocator locator;

  @Test
  @DisplayName("the raw-JDBC exemption is declared with a reason")
  void theExemptionIsDeclared() {
    AllowRawJdbc annotation = InjectTenantLocator.class.getAnnotation(AllowRawJdbc.class);

    assertThat(annotation).as("raw JDBC on a tenant-active table must opt out").isNotNull();
    assertThat(annotation.reason()).contains("tenant_id").contains("member");
  }

  @Test
  @DisplayName("the locator emits exactly the pinned primary-key SELECT of tenant_id")
  void theStatementIsPinned() throws Exception {
    assertThat(InjectTenantLocator.SELECT_INJECT_TENANT)
        .isEqualTo("SELECT i.tenant_id FROM injects i WHERE i.inject_id = ?");

    String source = Files.readString(SOURCE);
    List<String> sql = sqlLiterals(source);
    assertThat(sql)
        .as("the locator emits exactly one SQL statement")
        .containsExactly(InjectTenantLocator.SELECT_INJECT_TENANT);
    // The field declaration and the single call site: a second use of the template fails here
    assertThat(countOf(source, "jdbcTemplate")).as("one JDBC call site only").isEqualTo(2);
    assertThat(source).doesNotContain("java.sql.").doesNotContain("DataSource");
  }

  @Test
  @DisplayName("given a known inject, should answer its tenant")
  @SuppressWarnings("unchecked")
  void given_knownInject_should_answerItsTenant() {
    when(jdbcTemplate.query(
            eq(InjectTenantLocator.SELECT_INJECT_TENANT), any(RowMapper.class), eq("inject-1")))
        .thenReturn(List.of("tenant-1"));

    assertThat(locator.findInjectTenant("inject-1")).contains("tenant-1");
  }

  @Test
  @DisplayName("given an unknown inject or a blank tenant, should answer empty")
  @SuppressWarnings("unchecked")
  void given_unknownInjectOrBlankTenant_should_answerEmpty() {
    when(jdbcTemplate.query(
            eq(InjectTenantLocator.SELECT_INJECT_TENANT), any(RowMapper.class), eq("ghost")))
        .thenReturn(List.of());
    when(jdbcTemplate.query(
            eq(InjectTenantLocator.SELECT_INJECT_TENANT), any(RowMapper.class), eq("blank")))
        .thenReturn(Arrays.asList(" "));

    assertThat(locator.findInjectTenant("ghost")).isEmpty();
    assertThat(locator.findInjectTenant("blank")).isEmpty();
  }

  @Test
  @DisplayName("given no inject id, should not touch the database")
  void given_noInjectId_should_notQuery() {
    assertThat(locator.findInjectTenant(null)).isEmpty();
    assertThat(locator.findInjectTenant(" ")).isEmpty();
    verifyNoInteractions(jdbcTemplate);
  }

  /** Every one-line literal chain (folded) that opens with a SQL command head. */
  private static List<String> sqlLiterals(String source) {
    assertThat(source).as("no text block may hide a statement").doesNotContain("\"\"\"");
    assertThat(source).as("no unicode escape may hide a literal").doesNotContain("\\u");
    Pattern head =
        Pattern.compile(
            "^(?:INSERT|SELECT|UPDATE|DELETE|TRUNCATE|MERGE|CALL|WITH|COPY|DO)\\b",
            Pattern.CASE_INSENSITIVE);
    Matcher chains = Pattern.compile("\"[^\"\\n]*\"(?:\\s*\\+\\s*\"[^\"\\n]*\")*").matcher(source);
    List<String> found = new java.util.ArrayList<>();
    while (chains.find()) {
      StringBuilder joined = new StringBuilder();
      Matcher parts = Pattern.compile("\"([^\"\\n]*)\"").matcher(chains.group());
      while (parts.find()) {
        joined.append(parts.group(1));
      }
      String literal = joined.toString().strip();
      if (head.matcher(literal).find()) {
        found.add(literal);
      }
    }
    return found;
  }

  private static int countOf(String source, String needle) {
    int count = 0;
    for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
      count++;
    }
    return count;
  }
}
