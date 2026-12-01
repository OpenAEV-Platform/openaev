package io.openaev.api.agent;

import io.openaev.annotation.NoTenantScope;
import io.openaev.aop.AccessControl;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.swagger.v3.oas.annotations.Operation;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves the Android agent APK for QR-based enrollment from the agents page. Public, like the
 * implant binary download: the APK is not a secret, the enrollment token is carried separately.
 */
@RestController
@RequiredArgsConstructor
public class AndroidAgentApi {

  private static final MediaType APK_MEDIA_TYPE =
      MediaType.parseMediaType("application/vnd.android.package-archive");

  // Default to the intermediates path: it is produced by every build / install / Android Studio
  // Run, unlike outputs/ which only assembleDebug populates. Override for a real signed APK.
  @Value(
      "${openaev.android-agent.apk-path:openaev-android-agent/app/build/intermediates/apk/debug/app-debug.apk}")
  private String apkPath;

  private final PreviewFeatureService previewFeatureService;

  @GetMapping(value = "/api/agent/android/apk", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  @AccessControl(skipRBAC = true) // public download; covered by the /api/agent/** permitAll chain
  @NoTenantScope // serves a static APK, touches no tenant data
  @Transactional(readOnly = true)
  @Operation(summary = "Download the Android agent APK")
  public ResponseEntity<InputStreamResource> downloadAndroidAgentApk() throws IOException {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)) {
      throw new ElementNotFoundException("Android agent is not enabled");
    }
    File apk = new File(apkPath);
    if (!apk.isFile()) {
      throw new ElementNotFoundException(
          "Android agent APK not found; build it and set openaev.android-agent.apk-path");
    }
    HttpHeaders headers = new HttpHeaders();
    headers.add(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=openaev-agent.apk");
    // Stream from disk rather than buffering the whole APK in heap.
    return ResponseEntity.ok()
        .headers(headers)
        .contentType(APK_MEDIA_TYPE)
        .body(new InputStreamResource(new BufferedInputStream(new FileInputStream(apk))));
  }
}
