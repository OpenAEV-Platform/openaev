package io.openaev.rest;

import static io.openaev.rest.exercise.ExerciseApi.COMMUNICATION_ATTACHMENT_URI;
import static io.openaev.rest.mapper.MapperApi.EXPORT_URI;
import static io.openaev.rest.mapper.MapperApi.MAPPER_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Communication;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.CommunicationRepository;
import io.openaev.rest.mapper.form.ExportMapperInput;
import io.openaev.service.FileService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.CommunicationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * A download whose file name comes from a stored name (a mail attachment, a mapper) carries that
 * name in its {@code Content-Disposition} header as one file name, in ASCII, whatever characters
 * the name holds.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Download file names in the Content-Disposition header")
class DownloadFileNameHeaderTest extends IntegrationTest {

  static final String MAPPER_EXPORT_URI = MAPPER_URI + EXPORT_URI;

  /** A route serving a download, what it appends to the name it is given, and its body. */
  enum DownloadRoute {
    MAIL_ATTACHMENT("", "attachment-body"),
    MAPPER_EXPORT("-\\d{8}\\.json", "[]");

    private final String suffixPattern;
    private final String body;

    DownloadRoute(String suffixPattern, String body) {
      this.suffixPattern = suffixPattern;
      this.body = body;
    }
  }

  @Autowired private MockMvc mvc;
  @Autowired private InjectComposer injectComposer;
  @Autowired private CommunicationRepository communicationRepository;
  @Autowired private FileService fileService;
  @Autowired private EntityManager entityManager;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  @BeforeEach
  void setUp() {
    injectComposer.reset();
  }

  /**
   * Stores what the route serves under {@code fileName} in the default tenant, the caller's tenant,
   * and builds the request that downloads it.
   */
  private RequestBuilder downloadRequest(DownloadRoute route, String fileName) throws Exception {
    tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    return switch (route) {
      case MAIL_ATTACHMENT ->
          get(COMMUNICATION_ATTACHMENT_URI).param("file", storeAttachment(fileName));
      case MAPPER_EXPORT -> {
        ExportMapperInput input = new ExportMapperInput();
        input.setName(fileName);
        input.setIdsToExport(List.of());
        yield post(MAPPER_EXPORT_URI)
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(input))
            .with(csrf());
      }
    };
  }

  /** Stores a mail attachment as the mail import does: path and name from the attached file. */
  private String storeAttachment(String fileName) throws Exception {
    Inject inject =
        injectComposer
            .forInject(InjectFixture.getDefaultInject())
            .withTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID))
            .persist()
            .get();
    Communication communication = CommunicationFixture.createDefaultCommunication(inject);
    communicationRepository.save(communication);
    entityManager.flush();
    String path =
        fileService.uploadStream(
            Tenant.DEFAULT_TENANT_UUID,
            "/communications/" + communication.getId(),
            fileName,
            new ByteArrayInputStream(
                DownloadRoute.MAIL_ATTACHMENT.body.getBytes(StandardCharsets.UTF_8)));
    communication.setAttachments(new String[] {path});
    communicationRepository.save(communication);
    entityManager.flush();
    return path;
  }

  /**
   * Reads the file name a browser saves the download under: {@code filename*} when the header
   * carries it (RFC 6266, section 4.3), else {@code filename}. Spring's parser reads an encoded
   * word in {@code filename} before {@code filename*}, so the extended form is parsed alone.
   */
  private static String fileNameOf(MockHttpServletResponse response) {
    String header = response.getHeader(HttpHeaders.CONTENT_DISPOSITION);
    int extendedName = header.indexOf("filename*=");
    return ContentDisposition.parse(
            extendedName < 0 ? header : "attachment; " + header.substring(extendedName))
        .getFilename();
  }

  @Nested
  @DisplayName("A stored name served as the download's file name")
  class StoredFileName {

    static Stream<Arguments> namesWithSeparators() {
      return Stream.of(
          Arguments.of(DownloadRoute.MAIL_ATTACHMENT, "Q3 \"plan\"; v=2.txt"),
          Arguments.of(DownloadRoute.MAIL_ATTACHMENT, "会議 \"メモ\"; v=2 résumé.txt"),
          Arguments.of(DownloadRoute.MAPPER_EXPORT, "Q3\"plan\";v=2é"),
          Arguments.of(DownloadRoute.MAPPER_EXPORT, "会議メモ"));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("namesWithSeparators")
    @DisplayName("given_nameWithQuotesSemicolonsOrNonAscii_should_returnItAsOneAsciiFileName")
    void given_nameWithQuotesSemicolonsOrNonAscii_should_returnItAsOneAsciiFileName(
        DownloadRoute route, String fileName) throws Exception {
      // Arrange
      RequestBuilder request = downloadRequest(route, fileName);

      // Act
      MockHttpServletResponse response =
          mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();

      // Assert
      assertThat(fileNameOf(response)).matches(Pattern.quote(fileName) + route.suffixPattern);
      assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).matches("\\p{ASCII}+");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"=?UTF-8?B?cmVwb3J0LnR4dA==?=", "=?x-unsupported?B?cmVwb3J0LnR4dA==?="})
    @DisplayName("given_attachmentNameShapedAsEncodedWord_should_downloadUnderThatExactName")
    void given_attachmentNameShapedAsEncodedWord_should_downloadUnderThatExactName(String fileName)
        throws Exception {
      // Arrange
      RequestBuilder request = downloadRequest(DownloadRoute.MAIL_ATTACHMENT, fileName);

      // Act
      MockHttpServletResponse response =
          mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();

      // Assert
      assertThat(fileNameOf(response)).isEqualTo(fileName);
      assertThat(response.getContentAsString()).isEqualTo(DownloadRoute.MAIL_ATTACHMENT.body);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(DownloadRoute.class)
    @DisplayName("given_plainName_should_downloadUnderThatName")
    void given_plainName_should_downloadUnderThatName(DownloadRoute route) throws Exception {
      // Arrange
      String fileName = "report";
      RequestBuilder request = downloadRequest(route, fileName);

      // Act
      MockHttpServletResponse response =
          mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();

      // Assert
      assertThat(fileNameOf(response)).matches(Pattern.quote(fileName) + route.suffixPattern);
      assertThat(response.getContentAsString()).isEqualTo(route.body);
    }
  }
}
