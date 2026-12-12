package io.openaev.utils;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.api.threat_arsenal.ThreatArsenalApi;
import io.openaev.rest.mapper.MapperApi;
import io.openaev.utils.fixtures.EndpointFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.composers.EndpointComposer;
import io.openaev.utils.fixtures.composers.InjectorContractComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("CSV exports: text cells")
class CsvExportUtilsTest extends IntegrationTest {

  private static final String ENDPOINTS_QUERY = "/export/csv?csvType=" + CsvType.ENDPOINTS;
  private static final String CONTRACTS_QUERY = "/export/csv?csvType=" + CsvType.INJECTOR_CONTRACTS;

  @Autowired private MockMvc mvc;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;

  /** The export routes, each with the kind of row whose text cell it writes. */
  enum Export {
    ENDPOINTS_ON_SHORT_ROUTE(MapperApi.MAPPER_URI + ENDPOINTS_QUERY, true),
    ENDPOINTS_ON_TENANT_ROUTE(MapperApi.TENANT_MAPPER_URI + ENDPOINTS_QUERY, true),
    THREAT_ARSENAL_ON_SHORT_MAPPER_ROUTE(MapperApi.MAPPER_URI + CONTRACTS_QUERY, false),
    THREAT_ARSENAL_ON_TENANT_MAPPER_ROUTE(MapperApi.TENANT_MAPPER_URI + CONTRACTS_QUERY, false),
    THREAT_ARSENAL_ON_ITS_OWN_ROUTE(
        ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL + "/export/csv", false);

    private final String uri;
    private final boolean endpoints;

    Export(String uri, boolean endpoints) {
      this.uri = uri;
      this.endpoints = endpoints;
    }
  }

  @BeforeEach
  void setUp() {
    endpointComposer.reset();
    injectorContractComposer.reset();
  }

  @Nested
  @DisplayName("A text starting with a formula character")
  class TextStartingWithAFormulaCharacter {

    private static Stream<Arguments> exportsAndFormulaStarts() {
      return Stream.of(Export.values())
          .flatMap(
              export ->
                  Stream.of("=", "+", "-", "@", "\t", "\r")
                      .map(start -> Arguments.of(export, start)));
    }

    @ParameterizedTest(name = "{0}, text starting with {1}")
    @MethodSource("exportsAndFormulaStarts")
    @WithMockUser(isAdmin = true)
    @DisplayName("given a text starting with a formula character, should write it after a quote")
    void given_textStartingWithAFormulaCharacter_should_writeItAfterAQuote(
        Export export, String formulaStart) throws Exception {
      // Arrange
      String text = formulaStart + uniqueText();
      persistRowNamed(export, text);

      // Act
      String csv = exportCsv(export);

      // Assert
      assertThat(csv).contains(text);
      assertThat(csv).contains("\"'" + text + "\"");
    }
  }

  @Nested
  @DisplayName("A text starting with another character")
  class TextStartingWithAnotherCharacter {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Export.class)
    @WithMockUser(isAdmin = true)
    @DisplayName("given a text starting with a letter, should write it as it is")
    void given_textStartingWithALetter_should_writeItAsItIs(Export export) throws Exception {
      // Arrange
      String text = uniqueText();
      persistRowNamed(export, text);

      // Act
      String csv = exportCsv(export);

      // Assert
      assertThat(csv).contains("\"" + text + "\"");
      assertThat(csv).doesNotContain("'" + text);
    }
  }

  private static String uniqueText() {
    return "csv-export-cell-" + UUID.randomUUID();
  }

  private void persistRowNamed(Export export, String text) throws Exception {
    if (export.endpoints) {
      endpointComposer.forEndpoint(EndpointFixture.createEndpoint(text)).persist();
    } else {
      injectorContractComposer
          .forInjectorContract(InjectorContractFixture.createInjectorContract(Map.of("en", text)))
          .persist();
    }
    entityManager.flush();
    entityManager.clear();
  }

  private String exportCsv(Export export) throws Exception {
    return mvc.perform(
            post(tenantUri(export.uri))
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(new SearchPaginationInput()))
                .with(csrf()))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }
}
