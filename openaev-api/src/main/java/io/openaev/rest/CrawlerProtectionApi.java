package io.openaev.rest;

import io.openaev.aop.AccessControl;
import io.openaev.context.TxCtx;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Prevents search engines from crawling and indexing the platform.
 *
 * <p>Three layers of protection:
 *
 * <ol>
 *   <li>A {@code <meta name="robots">} tag in index.html (frontend build)
 *   <li>A global {@code X-Robots-Tag} HTTP header on every response ({@link
 *       io.openaev.config.CrawlerProtectionConfig})
 *   <li>Explicit {@code /robots.txt} and {@code /sitemap.xml} routes (this controller)
 * </ol>
 */
@RestController
public class CrawlerProtectionApi {

  static final String ROBOTS_TXT_BODY = "User-agent: *\nDisallow: /\n";

  static final String EMPTY_SITEMAP =
      """
      <?xml version="1.0" encoding="UTF-8"?>
      <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"></urlset>
      """;

  // -- robots.txt: disallow all crawlers on every path
  @GetMapping(path = "/robots.txt", produces = MediaType.TEXT_PLAIN_VALUE)
  @Transactional
  @AccessControl(skipRBAC = true)
  public ResponseEntity<String> robotsTxt(TxCtx ctx) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(1)).cachePublic())
        .body(ROBOTS_TXT_BODY);
  }

  // -- sitemap.xml: return an empty sitemap to discourage indexing
  @GetMapping(path = "/sitemap.xml", produces = MediaType.APPLICATION_XML_VALUE)
  @Transactional
  @AccessControl(skipRBAC = true)
  public ResponseEntity<String> sitemapXml(TxCtx ctx) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(1)).cachePublic())
        .body(EMPTY_SITEMAP);
  }
}
