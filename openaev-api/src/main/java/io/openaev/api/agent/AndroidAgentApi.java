package io.openaev.api.agent;

import static io.openaev.config.TenantUriUtils.TENANT_PREFIX;

import io.openaev.aop.AccessControl;
import io.openaev.context.TxCtx;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.ResourceUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves the Android agent APK for QR-based enrollment from the agents page of a tenant. Public,
 * like the other agent downloads under {@code /api/tenants/{tenantId}/agent}: the APK is not a
 * secret, and the enrollment token, which binds the phone to the tenant, is carried separately.
 */
@RestController
@RequiredArgsConstructor
public class AndroidAgentApi {

  public static final String TENANT_ANDROID_AGENT_APK_URI = TENANT_PREFIX + "/agent/android/apk";

  /** Where CI bundles the APK in the backend jar, like the agent binaries under {@code agents/}. */
  public static final String BUNDLED_APK_LOCATION = "classpath:android-agent/openaev-agent.apk";

  private static final MediaType APK_MEDIA_TYPE =
      MediaType.parseMediaType("application/vnd.android.package-archive");

  // A Spring resource location (classpath:..., file:...) or a plain file path. Defaults to the APK
  // bundled in the jar; set it to serve a local build or a customer-signed APK instead.
  @Value("${openaev.android-agent.apk-path:" + BUNDLED_APK_LOCATION + "}")
  private String apkLocation;

  private final PreviewFeatureService previewFeatureService;
  private final ResourceLoader resourceLoader;

  @GetMapping(
      value = TENANT_ANDROID_AGENT_APK_URI,
      produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  // Public download, covered by the /api/tenants/*/agent/** permitAll chain. An anonymous caller
  // gets the path tenant as its scope (TxCtxArgumentResolver), like the other agent downloads.
  @AccessControl(skipRBAC = true)
  @Transactional(readOnly = true)
  @Operation(summary = "Download the Android agent APK")
  public ResponseEntity<Resource> downloadAndroidAgentApk(TxCtx ctx) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)) {
      throw new ElementNotFoundException("Android agent is not enabled");
    }
    // A plain path goes through FileSystemResource: the web application context would otherwise
    // resolve it inside the servlet context, not on disk.
    Resource apk =
        ResourceUtils.isUrl(apkLocation)
            ? resourceLoader.getResource(apkLocation)
            : new FileSystemResource(apkLocation);
    if (!apk.isReadable()) {
      throw new ElementNotFoundException(
          "Android agent APK not found; check openaev.android-agent.apk-path");
    }
    // A Resource body is streamed by Spring, never buffered whole in heap.
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=openaev-agent.apk")
        .contentType(APK_MEDIA_TYPE)
        .body(apk);
  }
}
