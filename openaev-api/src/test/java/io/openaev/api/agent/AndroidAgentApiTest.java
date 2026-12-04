package io.openaev.api.agent;

import static io.openaev.api.agent.AndroidAgentApi.BUNDLED_APK_LOCATION;
import static io.openaev.api.agent.AndroidAgentApi.TENANT_ANDROID_AGENT_APK_URI;
import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.context.TxCtx;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@DisplayName("Android agent APK download")
class AndroidAgentApiTest extends IntegrationTest {

  private static final String APK_CONTENT_TYPE = "application/vnd.android.package-archive";

  @Autowired private MockMvc mvc;

  @MockitoBean private PreviewFeatureService previewFeatureService;

  @Nested
  @DisplayName("Over HTTP on a tenant route, without authentication")
  class Http {

    @Test
    @DisplayName("Given the preview feature is on, should serve the APK bundled in the jar")
    void given_featureOn_should_serveBundledApk() throws Exception {
      // Arrange
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)).thenReturn(true);
      byte[] bundled =
          new DefaultResourceLoader().getResource(BUNDLED_APK_LOCATION).getContentAsByteArray();

      // Act & Assert
      mvc.perform(get(TENANT_ANDROID_AGENT_APK_URI, DEFAULT_TENANT_UUID))
          .andExpect(status().isOk())
          .andExpect(content().contentType(APK_CONTENT_TYPE))
          .andExpect(
              header()
                  .string(
                      HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=openaev-agent.apk"))
          .andExpect(content().bytes(bundled));
    }

    @Test
    @DisplayName("Given the preview feature is off, should answer not found")
    void given_featureOff_should_answerNotFound() throws Exception {
      // Arrange
      when(previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)).thenReturn(false);

      // Act & Assert
      mvc.perform(get(TENANT_ANDROID_AGENT_APK_URI, DEFAULT_TENANT_UUID))
          .andExpect(status().isNotFound());
    }
  }

  @Nested
  @DisplayName("With openaev.android-agent.apk-path set")
  class PathOverride {

    private final PreviewFeatureService featureService = mock(PreviewFeatureService.class);
    private final AndroidAgentApi api =
        new AndroidAgentApi(featureService, new DefaultResourceLoader());

    @BeforeEach
    void enableFeature() {
      when(featureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)).thenReturn(true);
    }

    @ParameterizedTest(name = "location prefix \"{0}\"")
    @ValueSource(strings = {"", "file:"})
    @DisplayName("Given an existing file, as a plain path or a file: location, should serve it")
    void given_existingFile_should_serveIt(String prefix, @TempDir Path dir) throws Exception {
      // Arrange
      Path apk = Files.writeString(dir.resolve("custom.apk"), "customer-signed apk");
      ReflectionTestUtils.setField(api, "apkLocation", prefix + apk);

      // Act
      ResponseEntity<Resource> response =
          api.downloadAndroidAgentApk(TxCtx.forTenant(DEFAULT_TENANT_UUID));

      // Assert
      assertThat(response.getBody()).isNotNull();
      assertThat(response.getBody().getContentAsByteArray()).isEqualTo(Files.readAllBytes(apk));
    }

    @Test
    @DisplayName("Given a missing file, should answer not found, not fall back to the bundled APK")
    void given_missingFile_should_throwNotFound(@TempDir Path dir) {
      // Arrange
      ReflectionTestUtils.setField(api, "apkLocation", dir.resolve("missing.apk").toString());

      // Act & Assert
      assertThatThrownBy(() -> api.downloadAndroidAgentApk(TxCtx.forTenant(DEFAULT_TENANT_UUID)))
          .isInstanceOf(ElementNotFoundException.class);
    }
  }
}
