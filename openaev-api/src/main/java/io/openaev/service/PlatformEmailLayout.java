package io.openaev.service;

import freemarker.template.TemplateException;
import io.openaev.database.model.Setting;
import io.openaev.database.model.Theme;
import io.openaev.helper.TemplateHelper;
import io.openaev.service.settings.TenantSettingsService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.util.Map;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

/**
 * The branded layout of the emails the platform composes itself (logo, heading, footer), and the
 * blocks their bodies are made of. The layout is built with tables and inline styles: mail clients
 * drop stylesheets, and Outlook ignores most of the CSS box model.
 */
@Component
public class PlatformEmailLayout {

  private static final String TEMPLATE_PATH = "classpath:email/generic_template_en.html";

  // Filigran blue, the colour of the layout's top bar and footer link
  private static final String ACCENT = "#001bda";

  private static final String BUTTON =
      """
      <table border="0" cellpadding="0" cellspacing="0" style="margin: 24px 0;"><tbody><tr>
        <td align="center" bgcolor="%1$s" style="border-radius: 4px; background-color: %1$s;">
          <a href="%2$s" target="_blank" style="display: inline-block; padding: 12px 24px; font-size: 16px; font-weight: 600; color: #ffffff; text-decoration: none; border-radius: 4px;">%3$s</a>
        </td>
      </tr></tbody></table>""";

  private static final String CODE =
      """
      <p style="padding: 12px 16px; background-color: #f5f8fa; border: 1px solid #eaf0f6; border-radius: 4px; font-family: Consolas, 'Courier New', monospace; font-size: 14px; word-break: break-all; color: #33475b;">%s</p>""";

  // The custom logo of the light theme: the layout's header is white
  private static final String LOGO_URL_SETTING =
      TenantSettingsService.THEME_TYPE_LIGHT + "." + Theme.THEME_KEYS.LOGO_URL.key();

  private final String template;
  private final TenantSettingsService tenantSettingsService;

  public PlatformEmailLayout(
      ResourceLoader resourceLoader, TenantSettingsService tenantSettingsService) {
    this.template = readTemplate(resourceLoader);
    this.tenantSettingsService = tenantSettingsService;
  }

  /**
   * Wraps a body in the layout, under a heading, with the logo of the tenant's theme. Reads the
   * tenant's settings: call it in a transaction scoped to that tenant.
   *
   * @param tenantId the tenant whose theme the email follows
   * @param title plain text, escaped here
   * @param body HTML, inserted as is
   */
  public String render(String tenantId, String title, String body) {
    Map<String, Object> data =
        Map.of(
            "platformTitle",
            HtmlUtils.htmlEscape(title, StandardCharsets.UTF_8.name()),
            "body",
            body,
            "year",
            String.valueOf(Year.now().getValue()),
            "logoUrl",
            customLogoUrl(tenantId));
    try {
      return TemplateHelper.buildContentWithDataMap(template, data);
    } catch (IOException | TemplateException e) {
      throw new IllegalStateException("Failed to render the platform email layout", e);
    }
  }

  public static String paragraph(String html) {
    return "<p>" + html + "</p>";
  }

  /** A call to action drawn as a link: a {@code <button>} does nothing in a mail client. */
  public static String button(String href, String label) {
    return BUTTON.formatted(ACCENT, href, label);
  }

  /** A value the recipient copies or types in by hand. */
  public static String code(String value) {
    return CODE.formatted(value);
  }

  /** The logo set in the light theme, escaped for an attribute, or empty for the built-in one. */
  private String customLogoUrl(String tenantId) {
    return tenantSettingsService
        .findSetting(tenantId, LOGO_URL_SETTING)
        .map(Setting::getValue)
        .filter(StringUtils::hasText)
        .map(url -> HtmlUtils.htmlEscape(url, StandardCharsets.UTF_8.name()))
        .orElse("");
  }

  private static String readTemplate(ResourceLoader resourceLoader) {
    try (InputStream inputStream = resourceLoader.getResource(TEMPLATE_PATH).getInputStream()) {
      return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read the email layout " + TEMPLATE_PATH, e);
    }
  }
}
