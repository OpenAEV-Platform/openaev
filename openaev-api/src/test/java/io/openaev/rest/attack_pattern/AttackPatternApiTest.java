package io.openaev.rest.attack_pattern;

import static io.openaev.rest.attack_pattern.AttackPatternApi.ATTACK_PATTERN_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.AttackPattern;
import io.openaev.database.model.Filters;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.AttackPatternRepository;
import io.openaev.ee.EnterpriseEditionService;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.files.AttackPatternFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

@Transactional
@TestInstance(PER_CLASS)
public class AttackPatternApiTest extends IntegrationTest {
  @Autowired private Environment env;

  @MockitoBean private RestTemplate mockRestTemplate;
  @MockitoBean private EnterpriseEditionService mockEnterpriseEditionService;

  @Autowired private MockMvc mvc;
  @Autowired private AttackPatternRepository attackPatternRepository;

  @Nested
  @DisplayName("Search Attack Patterns")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  class SearchAttackPatterns {

    @Test
    @DisplayName("Should return only the technique whose external id is filtered on")
    void given_externalIdFilter_should_returnOnlyThatTechnique() throws Exception {
      // Arrange
      AttackPattern target =
          AttackPatternFixture.createAttackPatternsWithExternalId(
              "T9959", Tenant.DEFAULT_TENANT_UUID);
      AttackPattern subTechnique =
          AttackPatternFixture.createAttackPatternsWithExternalId(
              "T9959.001", Tenant.DEFAULT_TENANT_UUID);
      AttackPattern citing =
          AttackPatternFixture.createAttackPatternsWithExternalId(
              "T9905", Tenant.DEFAULT_TENANT_UUID);
      citing.setDescription("Often follows (Citation: https://attack.mitre.org/techniques/T9959)");
      attackPatternRepository.saveAll(List.of(target, subTechnique, citing));
      SearchPaginationInput input =
          PaginationFixture.simpleSearchWithAndOperator(
              "attack_pattern_external_id", "t9959", Filters.FilterOperator.eq);

      // Act & Assert
      mvc.perform(
              post(ATTACK_PATTERN_URI + "/search")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.totalElements").value(1))
          .andExpect(jsonPath("$.content[0].attack_pattern_external_id").value("T9959"));
    }
  }

  @Nested
  @DisplayName("Search Attack Patterns with AI Webservice")
  // attack_patterns is armed here, so the caller needs a real tenant membership: without one the
  // request scope is empty and the external-id lookup correctly reads nothing.
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  class AttackPatternWithTTPAIWebservice {

    @Test
    @DisplayName("Should throw an exception if no text and no files are provided")
    void given_noTextAndNoFiles_should_throwAnException() throws Exception {
      MockPart jsonPart = new MockPart("text", "".getBytes());

      mvc.perform(
              multipart(ATTACK_PATTERN_URI + "/search-with-ai")
                  .part(jsonPart)
                  .contentType(MediaType.MULTIPART_FORM_DATA)
                  .with(csrf()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("Either files or text must be provided"));
    }

    @Test
    @DisplayName("Should throw an exception if more than 5 files are provided")
    void given_moreThan5Files_should_throwAnException() throws Exception {
      MockPart jsonPart = new MockPart("text", "".getBytes());
      byte[] content = new byte[] {1, 2, 3, 4, 5}; // Example binary content
      MockMultipartFile mockFile =
          new MockMultipartFile("files", "mock-file.pdf", "application/pdf", content);
      MockMultipartFile mockFile2 =
          new MockMultipartFile("files", "mock-file.pdf", "application/pdf", content);
      MockMultipartFile mockFile3 =
          new MockMultipartFile("files", "mock-file.pdf", "application/pdf", content);
      MockMultipartFile mockFile4 =
          new MockMultipartFile("files", "mock-file.pdf", "application/pdf", content);
      MockMultipartFile mockFile5 =
          new MockMultipartFile("files", "mock-file.pdf", "application/pdf", content);
      MockMultipartFile mockFile6 =
          new MockMultipartFile("files", "mock-file.pdf", "application/pdf", content);

      mvc.perform(
              multipart(ATTACK_PATTERN_URI + "/search-with-ai")
                  .part(jsonPart)
                  .file(mockFile)
                  .file(mockFile2)
                  .file(mockFile3)
                  .file(mockFile4)
                  .file(mockFile5)
                  .file(mockFile6)
                  .contentType(MediaType.MULTIPART_FORM_DATA)
                  .with(csrf()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("Maximum of 5 files allowed"));
    }

    @Test
    @DisplayName("Should call AI webservice with text and files and return attackPatternsIds")
    void given_textAndFiles_should_returnAttackPatternsIds() throws Exception {
      AttackPattern attackPattern = AttackPatternFixture.createDefaultAttackPattern();
      attackPattern.setExternalId("T1057");
      // attack_patterns is v2-active, so the row carries no implicit tenant any more: the seed
      // attributes it to the tenant the request resolves to.
      attackPattern.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
      AttackPattern attackPatternSaved = attackPatternRepository.save(attackPattern);

      String url = Objects.requireNonNull(env.getProperty("ttp.extraction.ai.webservice.url"));
      Mockito.when(mockRestTemplate.postForEntity(eq(url), any(), any()))
          .thenReturn(
              new ResponseEntity<>(
                  """
                          {
                          "mock-file.pdf": [
                            {
                              "text": "Another file's text chunk",
                              "predictions": {
                                "T1057": 0.92
                              }
                            }
                          ]
                        }""",
                  HttpStatus.OK));
      Mockito.when(mockEnterpriseEditionService.getEnterpriseEditionLicensePem())
          .thenReturn("mock-certificate");
      MockPart jsonPart = new MockPart("text", "Test".getBytes());
      byte[] content = new byte[] {1, 2, 3, 4, 5}; // Example binary content
      MockMultipartFile mockFile =
          new MockMultipartFile("files", "mock-file.pdf", "application/pdf", content);

      String response =
          mvc.perform(
                  multipart(ATTACK_PATTERN_URI + "/search-with-ai")
                      .part(jsonPart)
                      .file(mockFile)
                      .contentType(MediaType.MULTIPART_FORM_DATA)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertNotNull(response);
      assertTrue(response.contains(attackPatternSaved.getId()));
    }
  }
}
