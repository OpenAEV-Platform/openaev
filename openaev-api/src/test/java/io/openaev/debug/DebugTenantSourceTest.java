package io.openaev.debug;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

@DisplayName("DebugTenantSource")
class DebugTenantSourceTest {

  private final DebugTenantSource source = new DebugTenantSource();

  @Test
  @DisplayName("uses the v2 path selector when present")
  void v2PathSelector() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/tenants/abc/mappers");
    request.setAttribute(
        HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("tenantId", "tenant-from-path"));

    assertThat(source.currentTenant(request)).isEqualTo("tenant-from-path");
  }

  @Test
  @DisplayName("uses the v2 X-Tenant-Ids header when there is no path selector")
  void v2HeaderSelector() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/mappers");
    request.addHeader("X-Tenant-Ids", "tenant-from-header");

    assertThat(source.currentTenant(request)).isEqualTo("tenant-from-header");
  }

  @Test
  @DisplayName("sanitises the caller-controlled selector (no log injection)")
  void sanitisesSelector() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/mappers");
    request.addHeader("X-Tenant-Ids", "abc\r\n2026 FAKE LOG LINE injected");

    String tenant = source.currentTenant(request);

    assertThat(tenant).doesNotContain("\n").doesNotContain("\r").doesNotContain(" ");
    assertThat(tenant).isEqualTo("abc2026FAKELOGLINEinjected");
  }

  @Test
  @DisplayName("a selector with no tenant-id characters gives no tenant")
  void blankAfterSanitisationGivesNoTenant() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/mappers");
    request.addHeader("X-Tenant-Ids", "\n\t  ");

    assertThat(source.currentTenant(request)).isNull();
  }

  @Test
  @DisplayName("a request that names no tenant gives no tenant")
  void noSelectorGivesNoTenant() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/tags");

    assertThat(source.currentTenant(request)).isNull();
  }
}
