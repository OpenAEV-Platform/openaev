package io.openaev.importer;

import static io.openaev.importer.ScenarioArchiveTestSupport.contentName;
import static io.openaev.rest.scenario.ScenarioApi.TENANT_SCENARIO_URI;
import static io.openaev.service.ImportService.ZIP_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Tenant;
import io.openaev.importer.ScenarioArchiveTestSupport.ArchiveDocument;
import io.openaev.service.FileService;
import io.openaev.utils.mockUser.WithMockUser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.apache.commons.compress.archivers.zip.Zip64Mode;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("An import stores the documents of an attachment archive")
class StoredAttachmentImportTest extends IntegrationTest {

  private static final String TENANT = Tenant.DEFAULT_TENANT_UUID;
  private static final byte[] PREAMBLE = "bytes no entry holds".getBytes(StandardCharsets.US_ASCII);

  @Autowired private MockMvc mvc;
  @Autowired private FileService fileService;
  @Autowired private ScenarioArchiveTestSupport archives;

  private final List<String> storedNames = new ArrayList<>();

  @AfterEach
  void removeStoredFiles() throws Exception {
    for (String name : storedNames) {
      fileService.deleteFile(TENANT, name);
    }
    storedNames.clear();
  }

  /** How an attachment archive is written. */
  enum Layout {
    SIZES_AFTER_THE_DATA,
    SIZES_AFTER_THE_DATA_ZIP_STANDARD,
    SIZES_AFTER_THE_DATA_AES,
    BYTES_AHEAD_OF_THE_ENTRIES,
    ZIP64;

    byte[] write(List<String> contents) throws IOException {
      return switch (this) {
        case SIZES_AFTER_THE_DATA -> archiveWithoutLocalSizes(contents, EncryptionMethod.NONE);
        case SIZES_AFTER_THE_DATA_ZIP_STANDARD ->
            archiveWithoutLocalSizes(contents, EncryptionMethod.ZIP_STANDARD);
        case SIZES_AFTER_THE_DATA_AES -> archiveWithoutLocalSizes(contents, EncryptionMethod.AES);
        case BYTES_AHEAD_OF_THE_ENTRIES -> archiveBehind(PREAMBLE, contents, Zip64Mode.Never);
        case ZIP64 -> archiveBehind(new byte[0], contents, Zip64Mode.Always);
      };
    }
  }

  @Nested
  @DisplayName("Layouts of an attachment archive")
  class Layouts {

    @ParameterizedTest(name = "{0}")
    @EnumSource(Layout.class)
    @DisplayName("each document of the archive is stored with its bytes")
    @WithMockUser(withCapabilities = Capability.MANAGE_ASSESSMENT, autoJoinDefaultTenant = true)
    void given_archiveLayout_should_storeEachDocument(Layout layout) throws Exception {
      // Arrange
      List<String> contents = List.of("first-" + UUID.randomUUID(), "second-" + UUID.randomUUID());
      contents.forEach(content -> storedNames.add(contentName(content)));
      List<ArchiveDocument> documents =
          contents.stream().map(StoredAttachmentImportTest::document).toList();
      MockMultipartFile archive =
          archives.scenarioArchive(
              "stored-" + UUID.randomUUID(),
              documents,
              Map.of("attachments.zip", layout.write(contents)),
              root -> {});

      // Act
      Throwable failed = catchThrowable(() -> importArchive(archive));

      // Assert
      assertThat(failed).isNull();
      for (String content : contents) {
        assertThat(archives.storedContent(TENANT, content + ".txt")).contains(content);
      }
    }
  }

  private void importArchive(MockMultipartFile archive) throws Exception {
    mvc.perform(multipart(TENANT_SCENARIO_URI + "/import", TENANT).file(archive).with(csrf()))
        .andExpect(status().is2xxSuccessful());
  }

  /** A document held by the entry named after its content. */
  private static ArchiveDocument document(String content) {
    return new ArchiveDocument(UUID.randomUUID().toString(), content + ".txt", content);
  }

  /** One entry per content, behind {@code preamble}. */
  private static byte[] archiveBehind(byte[] preamble, List<String> contents, Zip64Mode zip64)
      throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(out)) {
      zip.setUseZip64(zip64);
      zip.writePreamble(preamble);
      for (String content : contents) {
        zip.putArchiveEntry(new ZipArchiveEntry(content));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeArchiveEntry();
      }
    }
    return out.toByteArray();
  }

  /** One uncompressed entry per content; only its data descriptor and the directory size it. */
  private static byte[] archiveWithoutLocalSizes(List<String> contents, EncryptionMethod encryption)
      throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    List<Integer> localHeaders = new ArrayList<>();
    try (ZipOutputStream zip = new ZipOutputStream(out, ZIP_PASSWORD.toCharArray())) {
      for (String content : contents) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        ZipParameters parameters = new ZipParameters();
        parameters.setFileNameInZip(content);
        parameters.setCompressionMethod(CompressionMethod.STORE);
        parameters.setEntrySize(bytes.length);
        parameters.setEncryptFiles(encryption != EncryptionMethod.NONE);
        parameters.setEncryptionMethod(encryption);
        localHeaders.add(out.size());
        zip.putNextEntry(parameters);
        zip.write(bytes);
        zip.closeEntry();
      }
    }
    byte[] archive = out.toByteArray();
    localHeaders.forEach(header -> ByteBuffer.wrap(archive).putInt(header + ZipEntry.LOCLEN, 0));
    return archive;
  }
}
