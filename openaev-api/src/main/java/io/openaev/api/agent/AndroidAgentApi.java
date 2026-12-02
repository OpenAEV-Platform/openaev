package io.openaev.api.agent;

import io.openaev.annotation.NoTenantScope;
import io.openaev.aop.AccessControl;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves the Android agent APK for QR-based enrollment from the agents page. Public, like the
 * implant binary download: the APK is not a secret, the enrollment token is carried separately.
 */
@RestController
@RequiredArgsConstructor
public class AndroidAgentApi {

  public static final String ANDROID_AGENT_APK_URI = "/api/agent/android/apk";

  /** Where CI bundles the APK in the backend jar, like the agent binaries under {@code agents/}. */
  public static final String BUNDLED_APK_RESOURCE = "android-agent/openaev-agent.apk";

  private static final MediaType APK_MEDIA_TYPE =
      MediaType.parseMediaType("application/vnd.android.package-archive");

  // Empty by default: the APK bundled in the jar is served. Set it to serve another APK, such as
  // a local build (app/build/outputs/apk/debug/app-debug.apk) or a customer-signed one.
  @Value("${openaev.android-agent.apk-path:}")
  private String apkPath;

  private final PreviewFeatureService previewFeatureService;

  @GetMapping(value = ANDROID_AGENT_APK_URI, produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  @AccessControl(skipRBAC = true) // public download; covered by the /api/agent/** permitAll chain
  @NoTenantScope // serves a static APK, touches no tenant data
  @Transactional(readOnly = true)
  @Operation(summary = "Download the Android agent APK")
  public ResponseEntity<Resource> downloadAndroidAgentApk() {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)) {
      throw new ElementNotFoundException("Android agent is not enabled");
    }
    Resource apk =
        StringUtils.hasText(apkPath)
            ? new FileSystemResource(apkPath)
            : new ClassPathResource(BUNDLED_APK_RESOURCE);
    if (!apk.isReadable()) {
      throw new ElementNotFoundException(
          "Android agent APK not found; this build does not bundle it, set openaev.android-agent.apk-path");
    }
    // A Resource body is streamed by Spring, never buffered whole in heap.
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=openaev-agent.apk")
        .contentType(APK_MEDIA_TYPE)
        .body(apk);
  }
}
