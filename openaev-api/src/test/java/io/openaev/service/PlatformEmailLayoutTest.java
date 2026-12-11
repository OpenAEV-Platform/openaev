package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.openaev.database.model.Setting;
import io.openaev.service.settings.TenantSettingsService;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

@DisplayName("Platform email layout")
class PlatformEmailLayoutTest {

  private static final String TENANT_ID = "tenant-id";
  private static final String LOGO_SETTING = "light.logo_url";

  private TenantSettingsService tenantSettingsService;
  private PlatformEmailLayout layout;

  @BeforeEach
  void setUp() {
    tenantSettingsService = mock(TenantSettingsService.class);
    layout = new PlatformEmailLayout(new DefaultResourceLoader(), tenantSettingsService);
  }

  @Test
  @DisplayName("given_aCustomLightLogoOnTheTenant_should_showItsUrlEscaped")
  void given_aCustomLightLogoOnTheTenant_should_showItsUrlEscaped() {
    // Arrange
    Setting logo = new Setting();
    logo.setValue("https://cdn.example.com/logo.png?a=1&b=\"2\"");
    when(tenantSettingsService.findSetting(TENANT_ID, LOGO_SETTING)).thenReturn(Optional.of(logo));

    // Act
    String html = layout.render(TENANT_ID, "Title", "<p>Body</p>");

    // Assert
    assertThat(html)
        .contains("<img src=\"https://cdn.example.com/logo.png?a=1&amp;b=&quot;2&quot;\"")
        .doesNotContain("data:image/png;base64,");
  }

  @Test
  @DisplayName("given_noCustomLogoOnTheTenant_should_keepTheBuiltInLogo")
  void given_noCustomLogoOnTheTenant_should_keepTheBuiltInLogo() {
    // Arrange
    when(tenantSettingsService.findSetting(TENANT_ID, LOGO_SETTING)).thenReturn(Optional.empty());

    // Act
    String html = layout.render(TENANT_ID, "Title", "<p>Body</p>");

    // Assert
    assertThat(html).contains("<img src=\"data:image/png;base64,");
  }
}
