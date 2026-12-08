package io.openaev.notification.engine;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import io.openaev.config.OpenAEVConfig;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.NotificationTriggerType;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.User;
import io.openaev.database.repository.NotificationRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.security.ssrf.HostResolver;
import io.openaev.service.MailingService;
import io.openaev.utils.fixtures.UserFixture;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.apache.hc.client5.http.DnsResolver;
import org.springframework.core.io.ResourceLoader;

/** Servers, services and stubs shared by the webhook delivery tests. Close it after each test. */
final class WebhookTestFixture implements AutoCloseable {

  static final String HOST = "hook.example.com";
  private static final String PASSWORD = "changeit";
  static final Supplier<ProxySelector> DIRECT = selecting(() -> List.of(Proxy.NO_PROXY));

  /** Counts the lookups of the stubbed resolvers. */
  final AtomicInteger lookups = new AtomicInteger();

  final ExecutorService executor = Executors.newCachedThreadPool();
  private final List<HttpServer> servers = new CopyOnWriteArrayList<>();
  private final List<NotificationDispatchService> services = new CopyOnWriteArrayList<>();

  /** Starts a server on the given address that answers every path with the handler. */
  HttpServer serve(InetAddress bindAddress, int bindPort, HttpHandler handler) throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress(bindAddress, bindPort), 0);
    server.setExecutor(executor);
    server.createContext("/", handler);
    server.start();
    servers.add(server);
    return server;
  }

  /** Starts an https server that requires a client certificate. */
  HttpsServer serveTls(SSLContext context, HttpHandler handler) throws IOException {
    HttpsServer server = HttpsServer.create(new InetSocketAddress(loopback4(), 0), 0);
    server.setHttpsConfigurator(
        new HttpsConfigurator(context) {
          @Override
          public void configure(HttpsParameters params) {
            params.setNeedClientAuth(true);
          }
        });
    server.setExecutor(executor);
    server.createContext("/", handler);
    server.start();
    servers.add(server);
    return server;
  }

  /** A key store with one self-signed key valid for the name, made by the JDK keytool. */
  static KeyStore keysFor(String name) throws Exception {
    Path file = Files.createTempDirectory("webhook-tls").resolve(name + ".p12");
    Process keytool =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "k",
                "-keyalg",
                "RSA",
                "-dname",
                "CN=" + name,
                "-ext",
                "san=dns:" + name,
                "-storetype",
                "PKCS12",
                "-keystore",
                file.toString(),
                "-storepass",
                PASSWORD,
                "-keypass",
                PASSWORD)
            .redirectErrorStream(true)
            .start();
    keytool.getInputStream().readAllBytes();
    if (keytool.waitFor() != 0) {
      throw new IOException("keytool failed");
    }
    KeyStore keys = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(file)) {
      keys.load(in, PASSWORD.toCharArray());
    }
    Files.delete(file);
    Files.delete(file.getParent());
    return keys;
  }

  /** A TLS context with the given keys, trusting the certificates of the given key stores. */
  static SSLContext tls(KeyStore keys, KeyStore... trusted) throws Exception {
    KeyStore trust = KeyStore.getInstance("PKCS12");
    trust.load(null, null);
    for (KeyStore store : trusted) {
      trust.setCertificateEntry("t" + trust.size(), store.getCertificate("k"));
    }
    KeyManagerFactory keyManagers =
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keyManagers.init(keys, PASSWORD.toCharArray());
    TrustManagerFactory trustManagers =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trustManagers.init(trust);
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);
    return context;
  }

  /**
   * A service built while the given context is the JVM default one (it is restored right after).
   */
  NotificationDispatchService serviceWithDefaultTls(
      SSLContext context, WebhookTargetValidator validator, DnsResolver resolver) throws Exception {
    SSLContext previous = SSLContext.getDefault();
    SSLContext.setDefault(context);
    try {
      return service(validator, resolver, DIRECT);
    } finally {
      SSLContext.setDefault(previous);
    }
  }

  static InetAddress loopback4() throws UnknownHostException {
    return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
  }

  static InetAddress address(String host, int... octets) throws UnknownHostException {
    byte[] bytes = new byte[octets.length];
    for (int i = 0; i < octets.length; i++) {
      bytes[i] = (byte) octets[i];
    }
    return InetAddress.getByAddress(host, bytes);
  }

  /** The name answers with the local server, like a public name would, without any guard. */
  DnsResolver toLoopback() {
    return resolver(
        host -> {
          lookups.incrementAndGet();
          return new InetAddress[] {InetAddress.getByAddress(host, new byte[] {127, 0, 0, 1})};
        });
  }

  /**
   * The production guard on the answers of a stubbed lookup. An accepted name then reaches the
   * local server, like a public name would reach its public address.
   */
  DnsResolver guarded(InetAddress... answers) {
    DnsResolver guard =
        NotificationDispatchService.webhookDnsResolver(
            false,
            host -> {
              lookups.incrementAndGet();
              return answers;
            });
    return resolver(
        host -> {
          guard.resolve(host);
          return new InetAddress[] {InetAddress.getByAddress(host, new byte[] {127, 0, 0, 1})};
        });
  }

  private static DnsResolver resolver(HostResolver resolution) {
    return new DnsResolver() {
      @Override
      public InetAddress[] resolve(String host) throws UnknownHostException {
        return resolution.resolve(host);
      }

      @Override
      public String resolveCanonicalHostname(String host) {
        return host;
      }
    };
  }

  static Supplier<ProxySelector> selecting(Supplier<List<Proxy>> proxies) {
    ProxySelector selector =
        new ProxySelector() {
          @Override
          public List<Proxy> select(URI uri) {
            return proxies.get();
          }

          @Override
          public void connectFailed(URI uri, SocketAddress address, IOException failure) {
            // nothing to record
          }
        };
    return () -> selector;
  }

  /** A null resolver is the production wiring: the real lookup and the real proxy selection. */
  NotificationDispatchService service(
      WebhookTargetValidator validator,
      DnsResolver resolver,
      Supplier<ProxySelector> selector,
      Duration callDeadline) {
    UserRepository userRepository = mock(UserRepository.class);
    User user = UserFixture.getUser("Firstname", "Lastname", "user@example.com");
    when(userRepository.findById("u1")).thenReturn(Optional.of(user));
    OpenAEVConfig config = mock(OpenAEVConfig.class);
    when(config.getBaseUrl()).thenReturn("http://platform.example.com");
    NotificationRepository notifications = mock(NotificationRepository.class);
    MailingService mailing = mock(MailingService.class);
    ResourceLoader resources = mock(ResourceLoader.class);
    ObjectMapper mapper = new ObjectMapper();
    // Stand in for the real primitive: run the work on this thread
    TenantScopedTransaction tenantTx = mock(TenantScopedTransaction.class);
    doAnswer(invocation -> invocation.getArgument(1, Supplier.class).get())
        .when(tenantTx)
        .execute(any(TxCtx.class), any(Supplier.class));
    doAnswer(
            invocation -> {
              invocation.getArgument(1, Runnable.class).run();
              return null;
            })
        .when(tenantTx)
        .execute(any(TxCtx.class), any(Runnable.class));
    NotificationDispatchService service =
        resolver == null
            ? new NotificationDispatchService(
                notifications,
                userRepository,
                mailing,
                resources,
                mapper,
                config,
                validator,
                tenantTx)
            : new NotificationDispatchService(
                notifications,
                userRepository,
                mailing,
                resources,
                mapper,
                config,
                validator,
                tenantTx,
                resolver,
                selector,
                callDeadline);
    services.add(service);
    return service;
  }

  NotificationDispatchService service(
      WebhookTargetValidator validator, DnsResolver resolver, Supplier<ProxySelector> selector) {
    return service(validator, resolver, selector, Duration.ofSeconds(30));
  }

  static void dispatch(NotificationDispatchService service, Map<String, Object> configuration) {
    ResolvedNotifier notifier =
        new ResolvedNotifier("n1", "hook", NotifierType.WEBHOOK, configuration);
    ResolvedNotificationTrigger trigger =
        new ResolvedNotificationTrigger(
            "t1",
            "trigger",
            NotificationTriggerType.LIVE,
            null,
            null,
            null,
            null,
            null,
            null,
            List.of(),
            "tenant",
            List.of("u1"),
            List.of(notifier));
    service.dispatch(
        trigger,
        NotificationTriggerType.LIVE,
        List.of("u1"),
        List.of(new NotificationContent.Group("g", List.of())));
  }

  @Override
  public void close() throws IOException {
    servers.forEach(server -> server.stop(0));
    executor.shutdownNow();
    for (NotificationDispatchService service : services) {
      service.closeWebhookHttpClient();
    }
  }
}
