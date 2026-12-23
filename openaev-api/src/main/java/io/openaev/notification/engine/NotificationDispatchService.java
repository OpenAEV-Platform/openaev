package io.openaev.notification.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.config.OpenAEVConfig;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Notification;
import io.openaev.database.model.NotificationTriggerType;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.NotificationRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.security.ssrf.HostResolver;
import io.openaev.security.ssrf.PublicOnlyDnsResolver;
import io.openaev.security.ssrf.TimeoutHostResolver;
import io.openaev.security.ssrf.UnrestrictedDnsResolver;
import io.openaev.service.MailingService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.HttpRoute;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.SystemDefaultRoutePlanner;
import org.apache.hc.client5.http.routing.HttpRoutePlanner;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.io.ModalCloseable;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

/**
 * Publisher stage of the notifications engine: delivers a matched (trigger, users, content) tuple
 * through each of the trigger's notifiers - UI (persisted {@link Notification} + SSE via the entity
 * listener), email ({@link MailingService}) and webhook (templated HTTP call).
 */
@Service
@Slf4j
public class NotificationDispatchService {

  private static final String DEFAULT_EMAIL_TEMPLATE_PATH =
      "classpath:email/notification_template_default_en.html";
  private static final String DEFAULT_EMAIL_SUBJECT = "[OpenAEV] ${notification_name}";
  private static final Duration WEBHOOK_TIMEOUT = Duration.ofSeconds(30);
  // No connection is reused (each response is closed right after its status), so the pool only
  // holds the connections of the calls in flight. Its sizes are not a limit: they are far above the
  // number of calls a platform runs at once, so a call never waits for another one (no cap, as
  // with the JDK client).
  private static final int MAX_CONNECTIONS = 10_000;
  // Each call is bounded overall (connect and response headers), whatever the pace of the bytes
  // the target sends: the socket timeout alone restarts at every byte. The call runs on the
  // caller thread, which this bounds.
  private static final Duration CALL_DEADLINE = WEBHOOK_TIMEOUT;

  /** Headers a notifier configuration may not set (the same set the JDK HTTP client refuses). */
  private static final Set<String> RESTRICTED_HEADERS =
      Set.of("connection", "content-length", "expect", "host", "upgrade");

  private final NotificationRepository notificationRepository;
  private final UserRepository userRepository;
  private final MailingService mailingService;
  private final ResourceLoader resourceLoader;
  private final ObjectMapper mapper;
  private final OpenAEVConfig openAEVConfig;
  private final WebhookTargetValidator webhookTargetValidator;
  private final TenantScopedTransaction tenantTx;

  // Two clients: the direct one resolves the host through the shared resolver; the other one only
  // sends through the proxy the JVM selects (the proxy resolves the target, as before).
  private final CloseableHttpClient directClient;
  private final CloseableHttpClient proxyClient;
  private final Supplier<ProxySelector> proxySelector;
  private final Duration callDeadline;
  // One daemon thread shared by all calls: it only cancels the calls that reach their deadline.
  // Visible for tests.
  final ScheduledThreadPoolExecutor deadlines;

  private volatile String cachedDefaultEmailTemplate;

  /**
   * The production wiring: a direct webhook connection resolves its host once, through a bounded
   * lookup, to public addresses only unless {@link WebhookTargetValidator#allowsInternalTargets()}
   * is on; a call goes through the proxy the JVM selects, if any, and stops at {@code
   * CALL_DEADLINE}.
   */
  @Autowired
  public NotificationDispatchService(
      NotificationRepository notificationRepository,
      UserRepository userRepository,
      MailingService mailingService,
      ResourceLoader resourceLoader,
      ObjectMapper mapper,
      OpenAEVConfig openAEVConfig,
      WebhookTargetValidator webhookTargetValidator,
      TenantScopedTransaction tenantTx) {
    this(
        notificationRepository,
        userRepository,
        mailingService,
        resourceLoader,
        mapper,
        openAEVConfig,
        webhookTargetValidator,
        tenantTx,
        webhookDnsResolver(webhookTargetValidator.allowsInternalTargets(), createBoundedLookup()),
        // The JVM selection (http(s).proxyHost, nonProxyHosts), as the JDK client had. Tests do
        // not set these system properties, so they pass their own selector.
        ProxySelector::getDefault,
        CALL_DEADLINE);
  }

  /** Visible for tests: they choose how the host is resolved, the proxy and the call deadline. */
  NotificationDispatchService(
      NotificationRepository notificationRepository,
      UserRepository userRepository,
      MailingService mailingService,
      ResourceLoader resourceLoader,
      ObjectMapper mapper,
      OpenAEVConfig openAEVConfig,
      WebhookTargetValidator webhookTargetValidator,
      TenantScopedTransaction tenantTx,
      DnsResolver webhookDnsResolver,
      Supplier<ProxySelector> proxySelector,
      Duration callDeadline) {
    this.notificationRepository = notificationRepository;
    this.userRepository = userRepository;
    this.mailingService = mailingService;
    this.resourceLoader = resourceLoader;
    this.mapper = mapper;
    this.openAEVConfig = openAEVConfig;
    this.webhookTargetValidator = webhookTargetValidator;
    this.tenantTx = tenantTx;
    this.proxySelector = proxySelector;
    this.callDeadline = callDeadline;
    this.deadlines =
        new ScheduledThreadPoolExecutor(1, NotificationDispatchService::deadlineThread);
    this.deadlines.setRemoveOnCancelPolicy(true);
    this.directClient = newClient(webhookDnsResolver, null);
    this.proxyClient = newClient(proxyDnsResolver(), proxiedRoutesOnly(proxySelector));
  }

  private static Thread deadlineThread(Runnable task) {
    Thread thread = new Thread(task, "webhook-call-deadline");
    thread.setDaemon(true);
    return thread;
  }

  // The resolver of the proxy client only resolves the proxy host.
  private static CloseableHttpClient newClient(
      DnsResolver dnsResolver, HttpRoutePlanner routePlanner) {
    Timeout timeout = Timeout.of(WEBHOOK_TIMEOUT);
    PoolingHttpClientConnectionManagerBuilder connectionManager =
        PoolingHttpClientConnectionManagerBuilder.create()
            .setMaxConnTotal(MAX_CONNECTIONS)
            .setMaxConnPerRoute(MAX_CONNECTIONS)
            .setDefaultConnectionConfig(
                ConnectionConfig.custom()
                    .setConnectTimeout(timeout)
                    .setSocketTimeout(timeout)
                    .build());
    connectionManager.setDnsResolver(dnsResolver);
    connectionManager.setTlsSocketStrategy(tlsStrategy());
    HttpClientBuilder builder =
        HttpClients.custom()
            .setConnectionManager(connectionManager.build())
            // No "Upgrade: TLS" header on a plain http call: the JDK client sent none.
            .setDefaultRequestConfig(
                RequestConfig.custom()
                    .setResponseTimeout(timeout)
                    .setProtocolUpgradeEnabled(false)
                    .build())
            // A connection is never reused: a response without a body (204 on a persistent
            // connection) would otherwise go back to the pool before it is closed.
            .setConnectionReuseStrategy((request, response, context) -> false)
            .disableRedirectHandling()
            .disableCookieManagement()
            .disableAutomaticRetries()
            .disableContentCompression();
    if (routePlanner != null) {
      builder.setRoutePlanner(routePlanner);
    }
    return builder.build();
  }

  // The JVM default TLS context (javax.net.ssl.* key and trust stores, as the JDK client used) and
  // the JVM protocol and cipher settings; the certificate is checked against the URL host.
  private static TlsSocketStrategy tlsStrategy() {
    return DefaultClientTlsStrategy.createSystemDefault();
  }

  // The route planner of the proxy client: it follows the JVM proxy selection (not the
  // environment variables) and refuses a route that is not proxied, so that a connection resolved
  // by the default resolver is always one made to a proxy.
  private static HttpRoutePlanner proxiedRoutesOnly(Supplier<ProxySelector> selector) {
    ProxySelector current =
        new ProxySelector() {
          @Override
          public List<Proxy> select(URI uri) {
            return List.of(chosenProxy(selector.get(), uri));
          }

          @Override
          public void connectFailed(URI uri, SocketAddress address, IOException failure) {
            // nothing to record
          }
        };
    HttpRoutePlanner planner = new SystemDefaultRoutePlanner(current);
    return (target, context) -> {
      HttpRoute route = planner.determineRoute(target, context);
      if (route.getProxyHost() == null) {
        throw new HttpException("The webhook route is not proxied");
      }
      return route;
    };
  }

  // One rule for the choice of the client and for the route: the first entry that is not SOCKS
  // (the rule of the route planner), direct when there is none.
  private static Proxy chosenProxy(ProxySelector selector, URI uri) {
    List<Proxy> proxies = selector == null ? null : selector.select(uri);
    if (proxies != null) {
      for (Proxy proxy : proxies) {
        if (proxy.type() != Proxy.Type.SOCKS) {
          return proxy;
        }
      }
    }
    return Proxy.NO_PROXY;
  }

  private CloseableHttpClient clientFor(URI uri) {
    boolean viaProxy = chosenProxy(proxySelector.get(), uri).type() == Proxy.Type.HTTP;
    return viaProxy ? proxyClient : directClient;
  }

  // The proxy is an operator choice, so an internal address is fine; the lookup is bounded.
  private static DnsResolver proxyDnsResolver() {
    return new UnrestrictedDnsResolver(createBoundedLookup());
  }

  // The system lookup within the budget of the early check. Each call builds its own resolver, so
  // each client has its own pool of lookups.
  private static HostResolver createBoundedLookup() {
    return new TimeoutHostResolver(
        InetAddress::getAllByName,
        WebhookTargetValidator.DNS_LOOKUP_TIMEOUT,
        WebhookTargetValidator.MAX_CONCURRENT_DNS_LOOKUPS);
  }

  // The connection resolves the host itself, once, through the resolver of the report resource
  // fetcher (public addresses only): the addresses it connects to are the ones checked here.
  static DnsResolver webhookDnsResolver(boolean allowInternalTargets, HostResolver lookup) {
    return allowInternalTargets
        ? new UnrestrictedDnsResolver(lookup)
        : new PublicOnlyDnsResolver(lookup);
  }

  @PreDestroy
  void closeWebhookHttpClient() throws IOException {
    try {
      directClient.close();
    } finally {
      try {
        proxyClient.close();
      } finally {
        deadlines.shutdownNow();
      }
    }
  }

  /**
   * Delivers the given content groups to every recipient of the trigger through each of its
   * notifiers. Falls back to no-op when the trigger has no notifiers.
   *
   * <p>Must be called outside any transaction. Recipients are read and UI notifications written in
   * a short transaction scoped to the trigger's tenant. Templates are rendered and webhooks sent
   * after it commits, with no database connection held. The email send itself reads the tenant's
   * email integration, so it opens its own short scope once the email is rendered.
   */
  public void dispatch(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      List<String> recipientUserIds,
      List<NotificationContent.Group> groups) {
    if (groups.isEmpty() || trigger.notifiers().isEmpty()) {
      return;
    }
    List<Delivery> deliveries =
        tenantTx.execute(
            TxCtx.forTenant(trigger.tenantId()),
            () -> notifyInPlatform(trigger, notificationType, recipientUserIds, groups));
    for (Delivery delivery : deliveries) {
      try {
        switch (delivery.notifier().type()) {
          case EMAIL ->
              handleEmailNotification(
                  trigger, notificationType, delivery.user(), delivery.notifier(), groups);
          case WEBHOOK ->
              handleWebhookNotification(
                  trigger, notificationType, delivery.user(), delivery.notifier(), groups);
          case UI -> {
            // Written in the platform before any outbound delivery
          }
        }
      } catch (Exception e) {
        // A failing render or send costs this delivery only, not the next ones
        logDeliveryFailure(trigger, delivery.notifier(), delivery.user().getId(), e);
      }
    }
  }

  /** An outbound (email or webhook) delivery to one recipient. */
  private record Delivery(User user, ResolvedNotifier notifier) {}

  // Runs in the trigger's scope: writes the UI notifications and returns the outbound deliveries
  private List<Delivery> notifyInPlatform(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      List<String> recipientUserIds,
      List<NotificationContent.Group> groups) {
    List<Delivery> deliveries = new ArrayList<>();
    for (String userId : recipientUserIds) {
      Optional<User> user = userRepository.findById(userId);
      if (user.isEmpty()) {
        continue;
      }
      for (ResolvedNotifier notifier : trigger.notifiers()) {
        if (notifier.type() != NotifierType.UI) {
          deliveries.add(new Delivery(user.get(), notifier));
          continue;
        }
        // Not caught here: a failed write marks this transaction rollback-only, so the whole
        // scope fails and the caller logs it
        handleUiNotification(trigger, notificationType, user.get(), groups);
      }
    }
    return deliveries;
  }

  private void logDeliveryFailure(
      ResolvedNotificationTrigger trigger, ResolvedNotifier notifier, String userId, Throwable e) {
    log.error(
        "Notification dispatch failed (trigger {}, notifier {} [{}], user {})",
        trigger.id(),
        notifier.id(),
        notifier.type(),
        userId,
        e);
  }

  // -- UI --

  // Repository save is transactional by itself; the entity listener then streams the new
  // notification to the owning user's SSE sessions.
  private void handleUiNotification(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      User user,
      List<NotificationContent.Group> groups) {
    Notification notification = new Notification();
    notification.setName(trigger.name());
    notification.setType(notificationType);
    notification.setContent(NotificationContent.toContentJson(groups));
    notification.setUser(user);
    notification.setTenant(new Tenant(trigger.tenantId()));
    notificationRepository.save(notification);
  }

  // -- EMAIL --

  private void handleEmailNotification(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      User user,
      ResolvedNotifier notifier,
      List<NotificationContent.Group> groups)
      throws Exception {
    NotificationTemplate.Values values = templateValues(trigger, notificationType, user, groups);
    String subjectTemplate = stringConfig(notifier, "subject").orElse(DEFAULT_EMAIL_SUBJECT);
    String bodyTemplate = stringConfig(notifier, "template").orElseGet(this::defaultEmailTemplate);
    String subject = NotificationTemplate.renderText(subjectTemplate, values);
    String body = NotificationTemplate.renderHtml(bodyTemplate, values);
    // Rendered above, outside any scope. The send reads the tenant's email integration, so it
    // runs in its own short scope.
    tenantTx.execute(
        TxCtx.forTenant(trigger.tenantId()),
        () -> mailingService.sendEmail(subject, body, List.of(user), trigger.tenantId()));
  }

  // The classpath template is static: read it once (racing threads would just read it twice)
  private String defaultEmailTemplate() {
    String template = cachedDefaultEmailTemplate;
    if (template != null) {
      return template;
    }
    try (InputStream inputStream =
        resourceLoader.getResource(DEFAULT_EMAIL_TEMPLATE_PATH).getInputStream()) {
      template = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
      cachedDefaultEmailTemplate = template;
      return template;
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read default notification email template", e);
    }
  }

  // -- WEBHOOK --

  private void handleWebhookNotification(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      User user,
      ResolvedNotifier notifier,
      List<NotificationContent.Group> groups)
      throws Exception {
    String url =
        stringConfig(notifier, "url")
            .orElseThrow(() -> new IllegalStateException("Webhook notifier has no url"));
    // Re-validated at dispatch time: the stored configuration is raw JSON and could have
    // bypassed the API-time check (SSRF guard).
    URI uri = webhookTargetValidator.validateUrl(url);
    String verb = webhookTargetValidator.validateVerb(stringConfig(notifier, "verb").orElse(null));

    NotificationTemplate.Values values = templateValues(trigger, notificationType, user, groups);
    Optional<String> bodyTemplate = stringConfig(notifier, "template");
    String body =
        bodyTemplate.isPresent()
            ? NotificationTemplate.renderJson(bodyTemplate.get(), values, mapper)
            : mapper.writeValueAsString(defaultWebhookPayload(values));

    URI target = withoutUserInfo(uri);
    HttpUriRequestBase request = new HttpUriRequestBase(verb, target);
    request.setEntity(
        new ByteArrayEntity(
            body.getBytes(StandardCharsets.UTF_8), ContentType.create("application/json")));
    headersConfig(notifier)
        .forEach(
            (key, value) -> {
              if (key != null && !key.isBlank() && value != null) {
                requireSendableHeader(key, value);
                request.addHeader(key, value);
              }
            });
    int statusCode = send(clientFor(target), request);
    if (statusCode >= 400) {
      throw new IllegalStateException("Webhook notifier call failed with status " + statusCode);
    }
  }

  // The call is cancelled at the deadline, which releases its connection (or its wait for one).
  private int send(CloseableHttpClient client, HttpUriRequestBase request) throws IOException {
    AtomicBoolean expired = new AtomicBoolean();
    ScheduledFuture<?> deadline =
        deadlines.schedule(
            () -> {
              expired.set(true);
              request.cancel();
            },
            callDeadline.toMillis(),
            TimeUnit.MILLISECONDS);
    try {
      ClassicHttpResponse response = client.executeOpen(null, request, null);
      try {
        return response.getCode();
      } finally {
        // The body is not read: the connection is discarded, not drained.
        if (response instanceof ModalCloseable closeable) {
          closeable.close(CloseMode.IMMEDIATE);
        } else {
          response.close();
        }
      }
    } catch (IOException e) {
      if (expired.get()) {
        throw new IOException(
            "Webhook notifier call exceeded its deadline of " + callDeadline.toSeconds() + " s", e);
      }
      throw e;
    } finally {
      deadline.cancel(false);
    }
  }

  // The request URI carries no user info: the credentials of a URL are not sent as a header.
  private static URI withoutUserInfo(URI uri) {
    if (uri.getRawUserInfo() == null) {
      return uri;
    }
    String authority = uri.getRawAuthority();
    String hostAndPort = authority.substring(authority.lastIndexOf('@') + 1);
    return URI.create(
        uri.getScheme()
            + "://"
            + hostAndPort
            + (uri.getRawPath() == null ? "" : uri.getRawPath())
            + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
  }

  // The checks the JDK HTTP client applied to a request header (jdk.internal.net.http.common.Utils:
  // isValidName, isValidValue and the restricted header set): a name is an HTTP token, a value
  // holds no control character, and the client manages its own headers.
  private static void requireSendableHeader(String name, String value) {
    if (!isHeaderName(name)) {
      throw new IllegalArgumentException("invalid header name");
    }
    if (RESTRICTED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
      throw new IllegalArgumentException("restricted header name: " + name);
    }
    if (!isHeaderValue(value)) {
      throw new IllegalArgumentException("invalid header value for " + name);
    }
  }

  private static boolean isHeaderName(String name) {
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      boolean token =
          (c >= '0' && c <= '9')
              || (c >= 'a' && c <= 'z')
              || (c >= 'A' && c <= 'Z')
              || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
      if (!token) {
        return false;
      }
    }
    return true;
  }

  private static boolean isHeaderValue(String value) {
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (c > 0xFF || (c != ' ' && c != '\t' && (c < 0x21 || c == 0x7F))) {
        return false;
      }
    }
    return true;
  }

  // -- TEMPLATE DATA --

  private NotificationTemplate.Values templateValues(
      ResolvedNotificationTrigger trigger,
      NotificationTriggerType notificationType,
      User user,
      List<NotificationContent.Group> groups) {
    return new NotificationTemplate.Values(
        trigger.name(),
        notificationType.name().toLowerCase(),
        openAEVConfig.getBaseUrl(),
        user.getEmail(),
        user.getNameOrEmail(),
        groups);
  }

  private static Map<String, Object> defaultWebhookPayload(NotificationTemplate.Values values) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put(NotificationTemplate.NOTIFICATION_NAME, values.notificationName());
    payload.put(NotificationTemplate.NOTIFICATION_TYPE, values.notificationType());
    payload.put(NotificationTemplate.PLATFORM_URL, values.platformUrl());
    payload.put(NotificationTemplate.USER_EMAIL, values.userEmail());
    payload.put(NotificationTemplate.USER_NAME, values.userName());
    payload.put(NotificationTemplate.CONTENT, NotificationContent.toContentJson(values.content()));
    return payload;
  }

  private Optional<String> stringConfig(ResolvedNotifier notifier, String key) {
    Object value = notifier.configuration().get(key);
    if (value instanceof String stringValue && !stringValue.isBlank()) {
      return Optional.of(stringValue);
    }
    return Optional.empty();
  }

  @SuppressWarnings("unchecked")
  private Map<String, String> headersConfig(ResolvedNotifier notifier) {
    Object value = notifier.configuration().get("headers");
    if (value instanceof Map<?, ?> mapValue) {
      Map<String, String> headers = new HashMap<>();
      mapValue.forEach(
          (key, headerValue) -> {
            if (key != null && headerValue != null) {
              headers.put(String.valueOf(key), String.valueOf(headerValue));
            }
          });
      return headers;
    }
    return Map.of();
  }
}
