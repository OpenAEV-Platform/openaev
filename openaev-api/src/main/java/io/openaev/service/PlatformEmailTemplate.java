package io.openaev.service;

/**
 * HTML layout shared by the account emails the platform composes itself (account activation,
 * password reset). Styles are inline and the markup is a single column of block elements: email
 * clients drop a stylesheet and many of them ignore flexbox and grid.
 */
public final class PlatformEmailTemplate {

  private PlatformEmailTemplate() {}

  private static final String FONT =
      "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";

  private static final String LAYOUT =
      """
      <div style="margin:0;padding:24px;background-color:#f5f6fa;font-family:%s;">
        <div style="max-width:560px;margin:0 auto;padding:32px;background-color:#ffffff;border:1px solid #e3e5ec;border-radius:8px;color:#1f2633;font-size:15px;line-height:22px;">
          <div style="margin:0 0 24px 0;font-size:20px;font-weight:600;line-height:28px;color:#0f1420;">%s</div>
          %s
        </div>
        <div style="max-width:560px;margin:16px auto 0 auto;color:#6b7280;font-size:12px;line-height:18px;text-align:center;">Sent by OpenAEV.</div>
      </div>""";

  private static final String BUTTON =
      """
      <div style="margin:28px 0;">
        <a href="%s" style="display:inline-block;padding:12px 24px;background-color:#0f1420;color:#ffffff;font-size:15px;font-weight:600;text-decoration:none;border-radius:6px;">%s</a>
      </div>""";

  private static final String CODE =
      """
      <div style="margin:0 0 16px 0;padding:14px 16px;background-color:#f5f6fa;border:1px solid #e3e5ec;border-radius:6px;font-family:'SFMono-Regular',Consolas,'Liberation Mono',Menlo,monospace;font-size:14px;line-height:20px;word-break:break-all;color:#0f1420;">%s</div>""";

  /** Wraps the paragraphs of an account email in the shared layout. */
  public static String compose(String title, String content) {
    return LAYOUT.formatted(FONT, title, content);
  }

  /** A call-to-action rendered as a link: a {@code <button>} does nothing in an email client. */
  public static String button(String href, String label) {
    return BUTTON.formatted(href, label);
  }

  /** The code a recipient types in by hand when the link cannot be followed. */
  public static String code(String value) {
    return CODE.formatted(value);
  }

  public static String paragraph(String text) {
    return "<div style=\"margin:0 0 16px 0;\">%s</div>".formatted(text);
  }
}
