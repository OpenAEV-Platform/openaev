package io.openaev.authorisation;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.TlsConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.io.HttpClientConnectionManager;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class HttpClientFactory {

  /**
   * Bounds of a client built without explicit ones: the TCP connect and the TLS handshake, then the
   * wait for each read of the response. A request's own response timeout replaces the read bound
   * for that request (the XTM One chat stream sets 40 minutes).
   */
  static final Timeout DEFAULT_CONNECT_TIMEOUT = Timeout.ofSeconds(10);

  static final Timeout DEFAULT_READ_TIMEOUT = Timeout.ofMinutes(5);

  private final X509TrustManager trustManager;
  private final Timeout defaultConnectTimeout;
  private final Timeout defaultReadTimeout;

  @Autowired
  public HttpClientFactory(X509TrustManager trustManager) {
    this(trustManager, DEFAULT_CONNECT_TIMEOUT, DEFAULT_READ_TIMEOUT);
  }

  HttpClientFactory(
      X509TrustManager trustManager, Timeout defaultConnectTimeout, Timeout defaultReadTimeout) {
    this.trustManager = trustManager;
    this.defaultConnectTimeout = defaultConnectTimeout;
    this.defaultReadTimeout = defaultReadTimeout;
  }

  /** Create default httpClient for all the app with extra trusted certs */
  private CloseableHttpClient httpClientBuilder(
      boolean disableAutomaticRetries, Timeout connectTimeout, Timeout readTimeout) {
    HttpClientBuilder custom = HttpClients.custom();
    if (disableAutomaticRetries) {
      custom.disableAutomaticRetries();
    }
    try {
      SSLContext sslContext = SSLContext.getInstance("TLS");
      sslContext.init(null, new TrustManager[] {trustManager}, null);
      TlsSocketStrategy tlsStrategy =
          ClientTlsStrategyBuilder.create().setSslContext(sslContext).buildClassic();
      return custom
          .setConnectionManager(connectionManager(tlsStrategy, connectTimeout, readTimeout))
          .build();
    } catch (Exception e) {
      log.error("Unable to load the custom ssl context", e);
      return custom
          .setConnectionManager(connectionManager(null, connectTimeout, readTimeout))
          .build();
    }
  }

  private static HttpClientConnectionManager connectionManager(
      TlsSocketStrategy tlsStrategy, Timeout connectTimeout, Timeout readTimeout) {
    PoolingHttpClientConnectionManagerBuilder builder =
        PoolingHttpClientConnectionManagerBuilder.create();
    if (tlsStrategy != null) {
      builder.setTlsSocketStrategy(tlsStrategy);
    }
    return builder
        .setDefaultConnectionConfig(
            ConnectionConfig.custom()
                .setConnectTimeout(connectTimeout)
                .setSocketTimeout(readTimeout)
                .build())
        .setDefaultTlsConfig(TlsConfig.custom().setHandshakeTimeout(connectTimeout).build())
        .build();
  }

  /** Create default httpClient for all the app with extra trusted certs */
  public CloseableHttpClient httpClientCustom() {
    return httpClientBuilder(false, defaultConnectTimeout, defaultReadTimeout);
  }

  /**
   * Disable automatic retries so the client does not honor server-provided Retry-After (e.g. on
   * HTTP 429) by sleeping for the full delay before retrying, which would otherwise make
   * synchronous calls appear stuck for hours.
   */
  public CloseableHttpClient httpClientNoRetry() {
    return httpClientBuilder(true, defaultConnectTimeout, defaultReadTimeout);
  }

  /**
   * {@link #httpClientNoRetry()} with its own bound instead of the default ones: the TCP connect,
   * the TLS handshake and every socket read give up after {@code connectionTimeout}.
   */
  public CloseableHttpClient httpClientNoRetry(Timeout connectionTimeout) {
    return httpClientBuilder(true, connectionTimeout, connectionTimeout);
  }

  /**
   * Like {@link #httpClientNoRetry(Timeout)}, but gives up sooner on connecting than on reading: a
   * host that does not answer fails fast.
   */
  public CloseableHttpClient httpClientNoRetry(Timeout connectTimeout, Timeout readTimeout) {
    return httpClientBuilder(true, connectTimeout, readTimeout);
  }
}
