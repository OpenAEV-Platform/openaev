package io.openaev.xtmhub;

import static io.openaev.database.model.TenantXtmHubRegistration.ORGANIZATION_NAME_MAX_LENGTH;
import static org.apache.hc.core5.http.HttpHeaders.ACCEPT;
import static org.apache.hc.core5.http.HttpHeaders.CONTENT_TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openaev.authorisation.HttpClientFactory;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.NewsFeedType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.TenantXtmHubRegistration;
import io.openaev.database.model.User;
import io.openaev.database.repository.TenantRepository;
import io.openaev.database.repository.TenantXtmHubRegistrationRepository;
import io.openaev.ee.License;
import io.openaev.ee.LicenseTypeEnum;
import io.openaev.rest.exception.ForbiddenException;
import io.openaev.rest.settings.response.PlatformSettings;
import io.openaev.service.NewsFeedItemService;
import io.openaev.service.PlatformSettingsService;
import io.openaev.service.UserService;
import io.openaev.service.settings.TenantSettingsService;
import io.openaev.xtmhub.collector.XtmHubCollectorConfig;
import io.openaev.xtmhub.config.XtmHubConfig;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.model.HttpRequest;
import org.mockserver.socket.PortFactory;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class XtmHubServiceTest {

  private static final String GRAPHQL_PATH = "/graphql-api";
  private static final String HEADER_XTM_PLATFORM_TOKEN = "XTM-Hub-Platform-Token";
  private static final String HEADER_XTM_PLATFORM_ID = "XTM-Hub-Platform-Id";

  private static ClientAndServer mockServer;

  @Mock private PlatformSettingsService platformSettingsService;
  @Mock private UserService userService;
  @Mock private TenantSettingsService tenantSettingsService;
  @Mock private XtmHubEmailService xtmHubEmailService;
  @Mock private HttpClientFactory httpClientFactory;
  @Mock private TenantXtmHubRegistrationRepository tenantXtmHubRegistrationRepository;
  @Mock private TenantRepository tenantRepository;
  @Mock private TenantWriteScopeResolver tenantWriteScopeResolver;
  @Mock private TenantScopedTransaction tenantTx;
  @Mock private NewsFeedItemService newsFeedItemService;

  private XtmHubConfig xtmHubConfig;
  private XtmHubCollectorConfig xtmHubCollectorConfig;
  private XtmHubService xtmHubService;

  private PlatformSettings mockSettings;
  private LocalDateTime now;
  private LocalDateTime registrationDate;

  @BeforeAll
  static void startMockServer() {
    mockServer = ClientAndServer.startClientAndServer(PortFactory.findFreePort());
  }

  @AfterAll
  static void stopMockServer() {
    mockServer.stop();
  }

  @BeforeEach
  void setUp() {
    mockSettings = new PlatformSettings();
    now = LocalDateTime.now();
    registrationDate = now.minusDays(5);

    xtmHubConfig = new XtmHubConfig();
    xtmHubConfig.setUrl("http://localhost:" + mockServer.getLocalPort());
    xtmHubConfig.setConnectivityEmailEnable(true);
    // Not a Spring bean here: the cleanup retention is unset, so it resolves to its default.
    xtmHubCollectorConfig = new XtmHubCollectorConfig();

    // lenient: some tests (blank/null token) never reach the HTTP call
    lenient().when(httpClientFactory.httpClientCustom()).thenReturn(HttpClients.createDefault());
    // Default: no registration found
    lenient()
        .when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
        .thenReturn(Optional.empty());
    // Default: tenant found with default name
    lenient().when(tenantRepository.findById(any())).thenReturn(Optional.of(new Tenant()));
    // Default: build tenant URL from a fixed base URL
    lenient()
        .when(tenantSettingsService.buildTenantUrl(any()))
        .thenAnswer(inv -> "http://localhost/" + inv.getArgument(0));
    lenient()
        .when(tenantWriteScopeResolver.tenantForWrite(any(), any()))
        .thenAnswer(inv -> ((TxCtx.Restricted) inv.getArgument(0)).tenantIds().getFirst());
    lenient()
        .when(tenantTx.execute(any(TxCtx.class), ArgumentMatchers.<Supplier<Object>>any()))
        .thenAnswer(inv -> inv.<Supplier<Object>>getArgument(1).get());
    // The marker of a notified tenant is written in a short scoped transaction: run its work
    // inline.
    lenient()
        .doAnswer(
            inv -> {
              inv.<Runnable>getArgument(1).run();
              return null;
            })
        .when(tenantTx)
        .execute(any(TxCtx.class), ArgumentMatchers.<Runnable>any());
    // The notification flag is written in a platform-write transaction: run its work inline.
    lenient()
        .doAnswer(
            inv -> {
              inv.<Runnable>getArgument(1).run();
              return null;
            })
        .when(tenantTx)
        .executeAsPlatformWrite(any(TxCtx.class), ArgumentMatchers.<Runnable>any());
    // forEachTenant simulates the real per-tenant loop: derive tenant ids from
    // findAllByTenantNotDeleted(), then re-stub findByTenantId(tenantId) with doReturn (not
    // when(...).thenReturn(...), which would re-invoke and recurse into this very stub) so the
    // real code's per-tenant re-fetch sees the same registration the test seeded.
    lenient()
        .doAnswer(
            inv -> {
              Consumer<String> work = inv.getArgument(0);
              List<TenantXtmHubRegistration> registrations =
                  tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted();
              registrations.stream()
                  .map(registration -> registration.getTenant().getId())
                  .distinct()
                  .forEach(
                      tenantId -> {
                        registrations.stream()
                            .filter(
                                registration -> tenantId.equals(registration.getTenant().getId()))
                            .findFirst()
                            .ifPresent(
                                registration ->
                                    lenient()
                                        .doReturn(Optional.of(registration))
                                        .when(tenantXtmHubRegistrationRepository)
                                        .findByTenantId(tenantId));
                        work.accept(tenantId);
                      });
              return null;
            })
        .when(tenantTx)
        .forEachTenant(ArgumentMatchers.<Consumer<String>>any());

    XtmHubClient xtmHubClient =
        new XtmHubClient(xtmHubConfig, httpClientFactory, platformSettingsService);
    xtmHubClient.init();

    xtmHubService =
        new XtmHubService(
            platformSettingsService,
            userService,
            tenantSettingsService,
            xtmHubConfig,
            xtmHubClient,
            xtmHubEmailService,
            tenantXtmHubRegistrationRepository,
            tenantRepository,
            tenantWriteScopeResolver,
            tenantTx,
            newsFeedItemService,
            xtmHubCollectorConfig);
  }

  @AfterEach
  void resetMockServer() {
    mockServer.reset();
  }

  // =====================================================================
  // MockServer helpers
  // =====================================================================

  /** Stubs MockServer to return the given connectivity status label. */
  private void whenHubReturnsConnectivityStatus(String status) {
    mockServer
        .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
        .respond(
            response()
                .withStatusCode(200)
                .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
                .withBody(
                    "{\"data\":{\"refreshPlatformRegistrationConnectivityStatusSingleTenant\":{\"status\":\"%s\"}}}"
                        .formatted(status)));
  }

  /** Stubs MockServer to return the given autoRegister success flag. */
  private void whenHubAutoRegisters(boolean success) {
    mockServer
        .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
        .respond(
            response()
                .withStatusCode(200)
                .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
                .withBody(
                    "{\"data\":{\"autoRegisterPlatform\":{\"success\":%b}}}".formatted(success)));
  }

  /** Common GraphQL matcher with headers that all XtmHubClient POST calls should carry. */
  private HttpRequest graphqlPostRequestMatcher() {
    return request()
        .withMethod("POST")
        .withPath(GRAPHQL_PATH)
        .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
        .withHeader(ACCEPT, APPLICATION_JSON_VALUE);
  }

  private HttpRequest graphqlPostRequestMatcherWithPlatformAuth(String token, String platformId) {
    return graphqlPostRequestMatcher()
        .withHeader(HEADER_XTM_PLATFORM_TOKEN, token)
        .withHeader(HEADER_XTM_PLATFORM_ID, platformId);
  }

  /** Verifies a single POST to the GraphQL endpoint and returns its parsed JSON body. */
  private JsonObject verifySingleGraphqlPostRequestAndGetBody(HttpRequest requestMatcher) {
    mockServer.verify(requestMatcher);

    var recorded =
        mockServer.retrieveRecordedRequests(request().withMethod("POST").withPath(GRAPHQL_PATH));
    assertThat(recorded).hasSize(1);

    return JsonParser.parseString(recorded[0].getBodyAsString()).getAsJsonObject();
  }

  /**
   * Verifies that a POST to /graphql-api was made with the expected authentication headers, then
   * returns the parsed {@code variables.input} JSON object so each caller can assert only the
   * fields it cares about — avoiding fragile full-body matching.
   */
  private JsonObject verifyAutoRegisterRequest(String token, String platformId) {
    JsonObject body =
        verifySingleGraphqlPostRequestAndGetBody(
            graphqlPostRequestMatcherWithPlatformAuth(token, platformId));
    assertThat(body.get("query").getAsString()).contains("autoRegisterPlatform");
    return body.getAsJsonObject("variables").getAsJsonObject("input");
  }

  /** Verifies refresh-connectivity GraphQL request headers and body. */
  private void verifyRefreshConnectivityRequest(
      String platformId, String platformVersion, String token, String platformBaseUrl) {
    JsonObject body = verifySingleGraphqlPostRequestAndGetBody(graphqlPostRequestMatcher());
    assertThat(body.get("query").getAsString())
        .contains("refreshPlatformRegistrationConnectivityStatus");

    JsonObject input = body.getAsJsonObject("variables").getAsJsonObject("input");
    assertThat(input.get("platformId").getAsString()).isEqualTo(platformId);
    assertThat(input.get("platformVersion").getAsString()).isEqualTo(platformVersion);
    assertThat(input.get("token").getAsString()).isEqualTo(token);
    assertThat(input.get("platformIdentifier").getAsString()).isEqualTo("openaev");
    assertThat(input.get("url").getAsString())
        .isEqualTo(platformBaseUrl + "/" + Tenant.DEFAULT_TENANT_UUID);
    assertThat(input.get("tenantName").getAsString()).isEqualTo("Default Tenant");
  }

  /** Asserts that no HTTP request was made to the hub at all. */
  private void verifyNoRequestSentToHub() {
    assertThat(mockServer.retrieveRecordedRequests(request())).isEmpty();
  }

  /** Builds a TenantXtmHubRegistration for the given tenant, token and lastConnectivityCheck. */
  private TenantXtmHubRegistration buildRegistration(
      String tenantId, String token, LocalDateTime lastCheck) {
    TenantXtmHubRegistration registration = new TenantXtmHubRegistration();
    registration.setToken(token);
    registration.setRegistrationDate(registrationDate);
    registration.setRegistrationUserId("user-123");
    registration.setRegistrationUserName("John Doe");
    registration.setLastConnectivityCheck(lastCheck);
    Tenant tenant = new Tenant(tenantId);
    tenant.setName("Default Tenant");
    registration.setTenant(tenant);
    return registration;
  }

  /** Explicit single-tenant scope for tests exercising the default-tenant HTTP path. */
  private static TxCtx defaultTenantScope() {
    return TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID);
  }

  /**
   * Stubs MockServer to return connectivity statuses for multiple tenants from the all-tenants
   * mutation. The map key is tenantId, value is the status label.
   */
  private void whenHubReturnsAllTenantsConnectivityStatuses(Map<String, String> tenantStatuses) {
    StringBuilder statuses = new StringBuilder();
    tenantStatuses.forEach(
        (tenantId, status) -> {
          if (!statuses.isEmpty()) statuses.append(",");
          statuses.append("{\"tenantId\":\"%s\",\"status\":\"%s\"}".formatted(tenantId, status));
        });
    mockServer
        .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
        .respond(
            response()
                .withStatusCode(200)
                .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
                .withBody(
                    "{\"data\":{\"refreshPlatformRegistrationConnectivityStatusAllTenants\":{\"statuses\":[%s]}}}"
                        .formatted(statuses)));
  }

  @Nested
  @DisplayName("refreshConnectivity")
  class RefreshConnectivity {

    @Test
    @DisplayName("Should call XTM Hub refresh endpoint when registration is present")
    void whenRegistrationIsPresent_ShouldCallXtmHub() {
      // Given
      String token = "valid-token";
      String platformId = "platform-123";
      String platformVersion = "1.0.0";
      String platformBaseUrl = "http://localhost";
      LocalDateTime lastCheck = now.minusHours(1);

      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, token, lastCheck);
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));

      mockSettings.setPlatformId(platformId);
      mockSettings.setPlatformVersion(platformVersion);
      mockSettings.setPlatformBaseUrl(platformBaseUrl);
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      whenHubReturnsConnectivityStatus("active");

      // When
      xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      verifyRefreshConnectivityRequest(platformId, platformVersion, token, platformBaseUrl);
    }

    @Test
    @DisplayName("Should return null when no registration exists")
    void whenRegistrationIsAbsent_ShouldReturnNull() {
      // Given — repository returns empty by default (setUp)

      // When
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      assertNull(result);
      verifyNoRequestSentToHub();
      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());
    }

    @Test
    @DisplayName("Should remove XTM Hub registration when platform is not found in the hub")
    void whenPlatformIsNotFound_ShouldRemoveRegistration() {
      // Given
      String token = "valid-token";
      String platformId = "platform-123";
      String platformVersion = "1.0.0";

      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, token, now.minusHours(1));
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));

      mockSettings.setPlatformId(platformId);
      mockSettings.setPlatformVersion(platformVersion);
      mockSettings.setPlatformBaseUrl("http://localhost");

      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      whenHubReturnsConnectivityStatus("not_found");

      // When
      xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      verify(tenantXtmHubRegistrationRepository).deleteByTenantId(any());
      verifyNoInteractions(xtmHubEmailService);
    }

    @Test
    @DisplayName("Should update registration as REGISTERED when connectivity is ACTIVE")
    void whenConnectivityIsActive_ShouldUpdateAsRegistered() {
      // Given
      String token = "valid-token";
      LocalDateTime lastCheck = now.minusHours(12);

      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, token, lastCheck);
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");

      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      whenHubReturnsConnectivityStatus("active");
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      // When
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertEquals(captor.getValue(), result);
      assertThat(captor.getValue().getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.REGISTERED);

      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());
      verifyNoInteractions(xtmHubEmailService);
    }

    @Test
    @DisplayName("Should update registration as LOST_CONNECTIVITY when connectivity is inactive")
    void whenConnectivityIsInactive_ShouldUpdateAsLostConnectivity() {
      // Given
      String token = "valid-token";
      LocalDateTime lastCheck = now.minusHours(12);

      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, token, lastCheck);
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");

      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      whenHubReturnsConnectivityStatus("inactive");
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      // When
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertEquals(captor.getValue(), result);
      assertThat(captor.getValue().getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
      assertThat(captor.getValue().getLastConnectivityCheck()).isEqualTo(lastCheck);

      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());
    }

    @Test
    @DisplayName("Should handle null lastConnectivityCheck by using current time")
    void whenLastConnectivityCheckIsNull_ShouldUseCurrentTime() {
      // Given
      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, "valid-token", null);
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");

      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      whenHubReturnsConnectivityStatus("inactive");
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      // When
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      assertNotNull(result);
      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());
    }

    @Test
    @DisplayName("Should send a tenant name that needs JSON escaping intact")
    void whenTenantNameNeedsEscaping_ShouldSendItIntact() {
      // Given
      String tenantName = "Société \"Générale\" \\ 東京";
      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, "valid-token", now.minusHours(1));
      registration.getTenant().setName(tenantName);
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      whenHubReturnsConnectivityStatus("active");

      // When
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      JsonObject input =
          verifySingleGraphqlPostRequestAndGetBody(graphqlPostRequestMatcher())
              .getAsJsonObject("variables")
              .getAsJsonObject("input");
      assertThat(input.get("tenantName").getAsString()).isEqualTo(tenantName);
      assertThat(result.getRegistrationStatus()).isEqualTo(XtmHubRegistrationStatus.REGISTERED);
    }
  }

  /** Returns the parsed GraphQL body for the all-tenants request. */
  private JsonObject getAllTenantsRequestBody() {
    var recorded =
        mockServer.retrieveRecordedRequests(request().withMethod("POST").withPath(GRAPHQL_PATH));
    assertThat(recorded).hasSize(1);
    return JsonParser.parseString(recorded[0].getBodyAsString()).getAsJsonObject();
  }

  @Nested
  @DisplayName("refreshConnectivityAllTenants")
  class RefreshConnectivityAllTenants {

    @Test
    @DisplayName("Should do nothing when no registrations exist")
    void whenNoRegistrations_ShouldDoNothing() {
      // Given
      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()).thenReturn(List.of());

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then
      verifyNoRequestSentToHub();
      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());
      verify(tenantXtmHubRegistrationRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should save active tenants as REGISTERED and delete NOT_FOUND tenants")
    void whenMixedStatuses_ShouldSaveActiveAndDeleteNotFound() {
      // Given
      TenantXtmHubRegistration activeReg =
          buildRegistration("tenant-active", "token-1", now.minusHours(1));
      TenantXtmHubRegistration notFoundReg =
          buildRegistration("tenant-not-found", "token-2", now.minusHours(1));
      String activeTenantId = activeReg.getTenant().getId();
      String notFoundTenantId = notFoundReg.getTenant().getId();

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(List.of(activeReg, notFoundReg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(
          Map.of(activeTenantId, "active", notFoundTenantId, "not_found"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then
      verify(tenantXtmHubRegistrationRepository).deleteByTenantId(notFoundTenantId);
      verify(tenantXtmHubRegistrationRepository, never()).deleteByTenantId(activeTenantId);

      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository, times(1)).save(captor.capture());
      assertThat(captor.getValue().getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.REGISTERED);

      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService, times(1)).updateXTMHubEmailNotification(true);
    }

    @Test
    @DisplayName(
        "Should send email and update flag when tenant lost connectivity for more than 24h")
    void whenTenantLostConnectivityMoreThan24h_ShouldSendEmail() {
      // Given
      LocalDateTime lastCheck = now.minusHours(25);
      TenantXtmHubRegistration reg = buildRegistration("tenant-1", "token-1", lastCheck);
      String tenantId = reg.getTenant().getId();

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()).thenReturn(List.of(reg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(Map.of(tenantId, "inactive"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — tenant admin notified (per-tenant), platform admin notified (global, only tenant is
      // down)
      verify(xtmHubEmailService)
          .sendTenantLostConnectivityEmail(tenantId, "http://localhost/" + tenantId);
      verify(xtmHubEmailService).sendLostConnectivityEmail();
      verify(platformSettingsService).updateXTMHubEmailNotification(false);

      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository, times(2)).save(captor.capture());
      assertThat(captor.getValue().getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
      assertThat(captor.getValue().getLastConnectivityCheck()).isEqualTo(lastCheck);
      assertThat(captor.getValue().isConnectivityEmailEligible()).isFalse();
    }

    @Test
    @DisplayName("Should not send email when tenant lost connectivity for less than 24h")
    void whenTenantLostConnectivityLessThan24h_ShouldNotSendEmail() {
      // Given
      LocalDateTime lastCheck = now.minusHours(12);
      TenantXtmHubRegistration reg = buildRegistration("tenant-1", "token-1", lastCheck);
      String tenantId = reg.getTenant().getId();

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()).thenReturn(List.of(reg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(Map.of(tenantId, "inactive"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — connectivity is still lost, threshold not reached: flag is not touched
      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());

      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertThat(captor.getValue().getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
    }

    @Test
    @DisplayName(
        "Should not send global email when global flag is disabled, but still notify tenant admin")
    void whenEmailSendingIsDisabled_ShouldNotSendEmail() {
      // Given
      LocalDateTime lastCheck = now.minusHours(25);
      TenantXtmHubRegistration reg = buildRegistration("tenant-1", "token-1", lastCheck);
      String tenantId = reg.getTenant().getId();

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()).thenReturn(List.of(reg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("false");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(Map.of(tenantId, "inactive"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — per-tenant email is sent (the global flag does not affect it), global email is not
      verify(xtmHubEmailService)
          .sendTenantLostConnectivityEmail(tenantId, "http://localhost/" + tenantId);
      verify(xtmHubEmailService, never()).sendLostConnectivityEmail();
      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());
    }

    @Test
    @DisplayName("Should default to INACTIVE when hub does not return a status for a tenant")
    void whenHubMissesTenant_ShouldDefaultToInactive() {
      // Given
      TenantXtmHubRegistration reg = buildRegistration("tenant-1", "token-1", now.minusHours(1));

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()).thenReturn(List.of(reg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      // Hub returns statuses for a different tenant only
      whenHubReturnsAllTenantsConnectivityStatuses(Map.of("other-tenant", "active"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertThat(captor.getValue().getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
    }

    @Test
    @DisplayName(
        "Should send a single email when ALL tenants have lost connectivity for more than 24h")
    void whenAllTenantsLostConnectivityMoreThan24h_ShouldSendEmailOnce() {
      // Given
      TenantXtmHubRegistration reg1 = buildRegistration("tenant-1", "token-1", now.minusHours(25));
      TenantXtmHubRegistration reg2 = buildRegistration("tenant-2", "token-2", now.minusHours(30));

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(List.of(reg1, reg2));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(
          Map.of("tenant-1", "inactive", "tenant-2", "inactive"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — each tenant admin notified individually, platform admin notified once globally
      verify(xtmHubEmailService)
          .sendTenantLostConnectivityEmail("tenant-1", "http://localhost/tenant-1");
      verify(xtmHubEmailService)
          .sendTenantLostConnectivityEmail("tenant-2", "http://localhost/tenant-2");
      verify(xtmHubEmailService, times(1)).sendLostConnectivityEmail();
      verify(platformSettingsService).updateXTMHubEmailNotification(false);
    }

    @Test
    @DisplayName(
        "Should not send global email when only some tenants have lost connectivity, but notify the affected tenant admin")
    void whenOnlySomeTenantsLostConnectivity_ShouldNotSendEmail() {
      // Given
      TenantXtmHubRegistration reg1 = buildRegistration("tenant-1", "token-1", now.minusHours(25));
      TenantXtmHubRegistration reg2 = buildRegistration("tenant-2", "token-2", now.minusHours(1));

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(List.of(reg1, reg2));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(
          Map.of("tenant-1", "inactive", "tenant-2", "active"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — tenant-1 admin notified; no global email since tenant-2 is still active
      verify(xtmHubEmailService)
          .sendTenantLostConnectivityEmail("tenant-1", "http://localhost/tenant-1");
      verify(xtmHubEmailService, never()).sendLostConnectivityEmail();
      verify(platformSettingsService).updateXTMHubEmailNotification(true);
    }

    @Test
    @DisplayName(
        "Should not send email again and not reset flag when all tenants are still lost and email was already sent")
    void whenAllTenantsStillLostAndEmailAlreadySent_ShouldNotSendEmailAgain() {
      // Given — both flags disabled to simulate emails were already sent on a previous run
      TenantXtmHubRegistration reg = buildRegistration("tenant-1", "token-1", now.minusHours(30));
      reg.setConnectivityEmailEligible(false); // per-tenant email already sent
      String tenantId = reg.getTenant().getId();

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()).thenReturn(List.of(reg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("false"); // global email already sent
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(Map.of(tenantId, "inactive"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — no new email, and the flags are not touched (connectivity is still lost)
      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());
    }

    @Test
    @DisplayName("Should reset the email flag when connectivity is restored after having been lost")
    void whenConnectivityRestoredAfterLoss_ShouldResetEmailFlag() {
      // Given — both flags disabled to simulate emails were sent on a previous run
      TenantXtmHubRegistration reg = buildRegistration("tenant-1", "token-1", now.minusHours(30));
      reg.setConnectivityEmailEligible(false); // per-tenant email was sent
      String tenantId = reg.getTenant().getId();

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()).thenReturn(List.of(reg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("false"); // global email was sent
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(Map.of(tenantId, "active")); // now restored

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — both flags re-armed, no email sent
      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService).updateXTMHubEmailNotification(true);

      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository, times(2)).save(captor.capture());
      assertThat(captor.getAllValues())
          .anyMatch(TenantXtmHubRegistration::isConnectivityEmailEligible);
    }

    @Test
    @DisplayName("Should send email when no registrations exist after filtering NOT_FOUND")
    void whenAllRegistrationsAreNotFound_ShouldNotSendEmail() {
      // Given
      TenantXtmHubRegistration reg = buildRegistration("tenant-1", "token-1", now.minusHours(30));
      String tenantId = reg.getTenant().getId();

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted()).thenReturn(List.of(reg));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(Map.of(tenantId, "not_found"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — registration deleted, checkResults is empty, no email
      verify(tenantXtmHubRegistrationRepository).deleteByTenantId(tenantId);
      verifyNoInteractions(xtmHubEmailService);
      verify(platformSettingsService, never()).updateXTMHubEmailNotification(anyBoolean());
    }

    @Test
    @DisplayName("Should send correct url per tenant in the GraphQL request body")
    void whenRegistrationsExist_ShouldSendCorrectUrlPerTenant() {
      // Given
      TenantXtmHubRegistration reg1 = buildRegistration("tenant-1", "token-1", now.minusHours(1));
      TenantXtmHubRegistration reg2 = buildRegistration("tenant-2", "token-2", now.minusHours(1));

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(List.of(reg1, reg2));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(
          Map.of("tenant-1", "active", "tenant-2", "active"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then
      JsonArray tenants =
          getAllTenantsRequestBody()
              .getAsJsonObject("variables")
              .getAsJsonObject("input")
              .getAsJsonArray("tenants");

      assertThat(tenants).hasSize(2);
      tenants.forEach(
          element -> {
            JsonObject entry = element.getAsJsonObject();
            String tenantId = entry.get("tenantId").getAsString();
            String expectedUrl = "http://localhost/" + tenantId;
            assertThat(entry.get("url").getAsString()).isEqualTo(expectedUrl);
          });
    }

    @Test
    @DisplayName("Should ignore soft-deleted tenants and not call hub for them")
    void whenTenantIsSoftDeleted_ShouldNotBeIncludedInRefresh() {
      // Given — the repository already excludes soft-deleted tenants,
      // so only the non-deleted registration is returned.
      TenantXtmHubRegistration activeReg =
          buildRegistration("tenant-active", "token-active", now.minusHours(1));

      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(List.of(activeReg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);

      whenHubReturnsAllTenantsConnectivityStatuses(Map.of("tenant-active", "active"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then — only 1 tenant sent to hub (soft-deleted tenant is absent from the payload)
      JsonArray tenants =
          getAllTenantsRequestBody()
              .getAsJsonObject("variables")
              .getAsJsonObject("input")
              .getAsJsonArray("tenants");
      assertThat(tenants).hasSize(1);
      assertThat(tenants.get(0).getAsJsonObject().get("tenantId").getAsString())
          .isEqualTo("tenant-active");

      verify(tenantXtmHubRegistrationRepository, times(1)).save(any());
      verify(tenantXtmHubRegistrationRepository, never()).deleteByTenantId("tenant-deleted");
    }
  }

  @Nested
  @DisplayName("platformContract")
  class PlatformEdition {

    private License buildLicense(boolean enterprise, boolean validated) {
      License license = new License();
      license.setLicenseEnterprise(enterprise);
      license.setLicenseValidated(validated);
      return license;
    }

    private void givenPlatformSettings(License license) {
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setXtmHubShouldSendConnectivityEmail("true");
      mockSettings.setPlatformLicense(license);
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
    }

    private void givenDefaultTenantRegistration(License license) {
      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, "valid-token", now.minusHours(1));
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
      givenPlatformSettings(license);
    }

    private List<JsonObject> recordedRefreshInputs() {
      return Arrays.stream(
              mockServer.retrieveRecordedRequests(
                  request().withMethod("POST").withPath(GRAPHQL_PATH)))
          .map(
              recorded ->
                  JsonParser.parseString(recorded.getBodyAsString())
                      .getAsJsonObject()
                      .getAsJsonObject("variables")
                      .getAsJsonObject("input"))
          .toList();
    }

    @ParameterizedTest(name = "enterprise={0}, validated={1} -> {2}")
    @CsvSource({"true, true, EE", "true, false, CE", "false, true, CE", "false, false, CE"})
    @DisplayName("Should send the platform edition computed from the license with the refresh")
    void whenRefreshing_ShouldSendPlatformEditionFromLicense(
        boolean enterprise, boolean validated, String expectedContract) {
      // Given
      givenDefaultTenantRegistration(buildLicense(enterprise, validated));
      whenHubReturnsConnectivityStatus("active");

      // When
      xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      assertThat(recordedRefreshInputs())
          .singleElement()
          .satisfies(
              input ->
                  assertThat(input.get("platformContract").getAsString())
                      .isEqualTo(expectedContract));
    }

    @Test
    @DisplayName("Should send the CE edition when the platform has no license")
    void whenNoLicense_ShouldSendCommunityEdition() {
      // Given
      givenDefaultTenantRegistration(null);
      whenHubReturnsConnectivityStatus("active");

      // When
      xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      assertThat(recordedRefreshInputs())
          .singleElement()
          .satisfies(
              input -> assertThat(input.get("platformContract").getAsString()).isEqualTo("CE"));
    }

    @Test
    @DisplayName("Should send the platform edition with the all-tenants refresh")
    void whenRefreshingAllTenants_ShouldSendPlatformEdition() {
      // Given
      TenantXtmHubRegistration registration =
          buildRegistration("tenant-1", "token-1", now.minusHours(1));
      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(List.of(registration));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
      givenPlatformSettings(buildLicense(true, true));
      whenHubReturnsAllTenantsConnectivityStatuses(Map.of("tenant-1", "active"));

      // When
      xtmHubService.refreshConnectivityAllTenants();

      // Then
      assertThat(recordedRefreshInputs())
          .singleElement()
          .satisfies(
              input -> assertThat(input.get("platformContract").getAsString()).isEqualTo("EE"));
    }

    @ParameterizedTest(name = "body: {0}")
    @ValueSource(
        strings = {
          "<html><body>502 Bad Gateway</body></html>",
          "",
          "[]",
          "{\"errors\":\"unavailable\"}",
          "{\"errors\":[\"unavailable\"]}",
          "{\"errors\":[{\"extensions\":{\"code\":\"BAD_GATEWAY\"}}]}",
          "{\"errors\":[{\"message\":\"Field \\\"platformContract\\\" is not defined by type \\\"RefreshPlatformRegistrationConnectivityStatusSingleTenantInput\\\".\"}]}"
        })
    @DisplayName(
        "Should lose the connectivity without refreshing again when XTM Hub answers an error")
    void given_hubAnswersAnError_should_loseConnectivityWithoutRetry(String errorBody) {
      // Given
      givenDefaultTenantRegistration(buildLicense(true, true));
      mockServer
          .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
          .respond(response().withStatusCode(502).withBody(errorBody));

      // When
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Then
      assertThat(recordedRefreshInputs()).hasSize(1);
      assertThat(result.getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
    }
  }

  @Nested
  @DisplayName("autoRegister")
  class AutoRegister {

    @Test
    @DisplayName("Should compute contract level as CE for non-enterprise license")
    void withNonEnterpriseLicense_ShouldUseCEContract() {
      // Given
      String token = "valid-token";
      License license = new License();
      license.setLicenseEnterprise(false);
      mockSettings.setPlatformLicense(license);
      mockSettings.setPlatformId("platform-123");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      when(userService.globalCount()).thenReturn(1L);
      whenHubAutoRegisters(true);

      // When
      xtmHubService.autoRegister(defaultTenantScope(), token, null);

      // Then
      JsonObject input = verifyAutoRegisterRequest(token, "platform-123");
      assertThat(input.getAsJsonObject("platform").get("contract").getAsString()).isEqualTo("CE");
    }

    @Test
    @DisplayName("Should compute contract level as trial for enterprise trial license")
    void withEnterpriseTrialLicense_ShouldUseTrialContract() {
      // Given
      String token = "valid-token";
      License license = new License();
      license.setLicenseEnterprise(true);
      license.setType(LicenseTypeEnum.trial);
      mockSettings.setPlatformLicense(license);
      mockSettings.setPlatformId("platform-123");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      when(userService.globalCount()).thenReturn(1L);
      whenHubAutoRegisters(true);

      // When
      xtmHubService.autoRegister(defaultTenantScope(), token, null);

      // Then
      JsonObject input = verifyAutoRegisterRequest(token, "platform-123");
      assertThat(input.getAsJsonObject("platform").get("contract").getAsString())
          .isEqualTo("trial");
    }

    @Test
    @DisplayName("Should compute contract level as EE for enterprise license")
    void withEnterpriseStandardLicense_ShouldUseEEContract() {
      // Given
      String token = "valid-token";
      License license = new License();
      license.setLicenseEnterprise(true);
      license.setType(LicenseTypeEnum.standard);
      mockSettings.setPlatformLicense(license);
      mockSettings.setPlatformId("platform-123");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      when(userService.globalCount()).thenReturn(1L);
      whenHubAutoRegisters(true);

      // When
      xtmHubService.autoRegister(defaultTenantScope(), token, null);

      // Then
      JsonObject input = verifyAutoRegisterRequest(token, "platform-123");
      assertThat(input.getAsJsonObject("platform").get("contract").getAsString()).isEqualTo("EE");
    }

    @Test
    @DisplayName("Should update registration entity when auto-register succeeds")
    void whenSuccessful_ShouldUpdateRegistrationStatus() {
      // Given
      String token = "valid-token";
      License license = new License();
      license.setLicenseEnterprise(true);
      license.setType(LicenseTypeEnum.trial);
      mockSettings.setPlatformLicense(license);
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformName("Test Platform");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setPlatformVersion("1.0.0");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      when(userService.globalCount()).thenReturn(1L);
      whenHubAutoRegisters(true);

      // When
      xtmHubService.autoRegister(defaultTenantScope(), token, null);

      // Then
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      TenantXtmHubRegistration saved = captor.getValue();
      assertThat(saved.getToken()).isEqualTo(token);
      assertThat(saved.getRegistrationStatus()).isEqualTo(XtmHubRegistrationStatus.REGISTERED);
      assertThat(saved.getRegistrationDate()).isNotNull();
      assertThat(saved.getLastConnectivityCheck()).isNotNull();
      assertThat(saved.isConnectivityEmailEligible()).isTrue();
    }

    @ParameterizedTest(name = "organizationName #{index}")
    @MethodSource("io.openaev.xtmhub.XtmHubServiceTest#organizationNames")
    @DisplayName(
        "Should store the name of the XTM Hub organization sent on auto-register, truncated to the"
            + " column length")
    void given_organizationName_should_storeIt(String given, String stored) {
      // Arrange
      mockSettings.setPlatformLicense(new License());
      mockSettings.setPlatformId("platform-123");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      when(userService.globalCount()).thenReturn(1L);
      whenHubAutoRegisters(true);

      // Act
      xtmHubService.autoRegister(defaultTenantScope(), "valid-token", given);

      // Assert
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertThat(captor.getValue().getOrganizationName()).isEqualTo(stored);
    }

    @Test
    @DisplayName("Should send correct platform payload to XTM Hub")
    void whenSuccessful_ShouldSendCorrectPayloadToHub() {
      // Given
      String token = "valid-token";
      License license = new License();
      license.setLicenseEnterprise(true);
      license.setType(LicenseTypeEnum.trial);
      mockSettings.setPlatformLicense(license);
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformName("Test Platform");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setPlatformVersion("1.0.0");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      when(userService.globalCount()).thenReturn(1L);
      Tenant tenant = new Tenant();
      tenant.setName("My Tenant");
      when(tenantRepository.findById(Tenant.DEFAULT_TENANT_UUID)).thenReturn(Optional.of(tenant));
      whenHubAutoRegisters(true);

      // When
      xtmHubService.autoRegister(defaultTenantScope(), token, null);

      // Then
      JsonObject input = verifyAutoRegisterRequest(token, "platform-123");
      JsonObject platform = input.getAsJsonObject("platform");
      assertThat(platform.get("contract").getAsString()).isEqualTo("trial");
      assertThat(platform.get("id").getAsString()).isEqualTo("platform-123");
      assertThat(platform.get("title").getAsString()).isEqualTo("Test Platform");
      assertThat(platform.get("url").getAsString()).isEqualTo("http://localhost");
      assertThat(platform.get("version").getAsString()).isEqualTo("1.0.0");
      assertThat(platform.get("tenantId").getAsString()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
      assertThat(platform.get("tenantName").getAsString()).isEqualTo("My Tenant");
      assertThat(input.get("existing_users_count").getAsLong()).isEqualTo(1L);
    }

    @Test
    @DisplayName("Should throw BAD_GATEWAY when XtmHub client returns false")
    void whenClientReturnsFalse_ShouldThrowBadGateway() {
      // Given
      String token = "valid-token";
      License license = new License();
      license.setLicenseEnterprise(false);
      mockSettings.setPlatformLicense(license);
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformName("Test Platform");
      mockSettings.setPlatformBaseUrl("http://localhost");
      mockSettings.setPlatformVersion("1.0.0");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      when(userService.globalCount()).thenReturn((long) 1);
      whenHubAutoRegisters(false);

      // When
      ResponseStatusException exception =
          assertThrows(
              ResponseStatusException.class,
              () -> xtmHubService.autoRegister(defaultTenantScope(), token, null));

      // Then
      assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatusCode());
      assertNotNull(exception.getReason());
      assertTrue(exception.getReason().contains("Failed to register"));

      verify(tenantXtmHubRegistrationRepository, never()).save(any(TenantXtmHubRegistration.class));
    }
  }

  /** An organization name from the hub, and the value stored for it. */
  static Stream<Arguments> organizationNames() {
    String longest = "a".repeat(ORGANIZATION_NAME_MAX_LENGTH);
    return Stream.of(
        Arguments.of("Filigran Workspace", "Filigran Workspace"),
        Arguments.of(longest, longest),
        Arguments.of(longest + "b", longest));
  }

  @Nested
  @DisplayName("register")
  class Register {

    @Test
    @DisplayName(
        "Should set registration user name from full name when first and last name are set")
    void whenUserHasFirstAndLastName_ShouldUseFullNameAsRegistrationUserName() {
      // Given
      String token = "valid-token";
      User user = new User();
      user.setId("user-123");
      user.setFirstname("John");
      user.setLastname("Doe");
      user.setEmail("john.doe@example.com");
      when(userService.currentUser()).thenReturn(user);
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      // When
      xtmHubService.register(defaultTenantScope(), token, null);

      // Then
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertThat(captor.getValue().getRegistrationUserName()).isEqualTo("John Doe");
    }

    @Test
    @DisplayName(
        "Should fall back to email as registration user name when first or last name is null")
    void whenUserHasNoFirstOrLastName_ShouldUseEmailAsRegistrationUserName() {
      // Given
      String token = "valid-token";
      User user = new User();
      user.setId("user-456");
      user.setFirstname(null);
      user.setLastname(null);
      user.setEmail("noname@example.com");
      when(userService.currentUser()).thenReturn(user);
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      // When
      xtmHubService.register(defaultTenantScope(), token, null);

      // Then
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertThat(captor.getValue().getRegistrationUserName()).isEqualTo("noname@example.com");
    }

    @Test
    @DisplayName(
        "Should fall back to email as registration user name when first or last name is blank")
    void whenUserHasBlankFirstOrLastName_ShouldUseEmailAsRegistrationUserName() {
      // Given
      String token = "valid-token";
      User user = new User();
      user.setId("user-789");
      user.setFirstname("  ");
      user.setLastname("");
      user.setEmail("blank@example.com");
      when(userService.currentUser()).thenReturn(user);
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      // When
      xtmHubService.register(defaultTenantScope(), token, null);

      // Then
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertThat(captor.getValue().getRegistrationUserName()).isEqualTo("blank@example.com");
    }

    @ParameterizedTest(name = "organizationName #{index}")
    @MethodSource("io.openaev.xtmhub.XtmHubServiceTest#organizationNames")
    @DisplayName(
        "Should store the name of the XTM Hub organization the platform is registered in, truncated"
            + " to the column length")
    void given_organizationName_should_storeIt(String given, String stored) {
      // Arrange
      User user = new User();
      user.setId("user-123");
      user.setEmail("john.doe@example.com");
      when(userService.currentUser()).thenReturn(user);
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

      // Act
      xtmHubService.register(defaultTenantScope(), "valid-token", given);

      // Assert
      ArgumentCaptor<TenantXtmHubRegistration> captor =
          ArgumentCaptor.forClass(TenantXtmHubRegistration.class);
      verify(tenantXtmHubRegistrationRepository).save(captor.capture());
      assertThat(captor.getValue().getOrganizationName()).isEqualTo(stored);
    }
  }

  @Nested
  @DisplayName("unregister")
  class Unregister {

    @Test
    @DisplayName("Should delete tenant registration")
    void shouldDeleteTenantRegistration() {
      // When
      xtmHubService.unregister(defaultTenantScope());

      // Then
      verify(tenantXtmHubRegistrationRepository).deleteByTenantId(Tenant.DEFAULT_TENANT_UUID);
    }
  }

  @Nested
  @DisplayName("syncNewsFeed")
  class SyncNewsFeed {

    private static final String PLATFORM_ID = "platform-123";
    private static final String FIRST_TOKEN = "first-token";
    private static final String SECOND_TOKEN = "second-token";
    private static final String ITEM =
        """
        {"id":"hub-1","title":"New scenario","type":"RESOURCE_SCENARIO","tags":["phishing"],
         "metadata":[{"key":"document_id","value":"doc-1"},{"key":"url_path","value":"/scenarios/1"}],
         "creation_date":"2026-10-20T10:15:30.000Z","is_deleted":false}
        """;
    private static final String ITEMS_RESPONSE =
        """
        {"data":{"consumeProvisionedNewsFeedItems":{"news_feed_items":[%s],
         "available_news_feed_types":["RESOURCE_SCENARIO"]}}}
        """
            .formatted(ITEM);

    @BeforeEach
    void setPlatformId() {
      mockSettings.setPlatformId(PLATFORM_ID);
      lenient().when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      // the client closes the HTTP client after each call, so a fallback needs a fresh one; like
      // the factory's, it never retries a request
      lenient()
          .when(httpClientFactory.httpClientNoRetry(any(Timeout.class)))
          .thenAnswer(inv -> HttpClients.custom().disableAutomaticRetries().build());
    }

    private TenantXtmHubRegistration registered(
        String tenantId, String token, LocalDateTime registeredAt) {
      TenantXtmHubRegistration registration = buildRegistration(tenantId, token, now);
      registration.setRegistrationDate(registeredAt);
      registration.setRegistrationStatus(XtmHubRegistrationStatus.REGISTERED);
      return registration;
    }

    private void givenRegistrations(TenantXtmHubRegistration... registrations) {
      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(Arrays.asList(registrations));
    }

    private void givenHubAnswers(String token, int statusCode, String body) {
      mockServer
          .when(graphqlPostRequestMatcherWithPlatformAuth(token, PLATFORM_ID))
          .respond(
              response()
                  .withStatusCode(statusCode)
                  .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
                  .withBody(body));
    }

    private static String errorResponse(String message) {
      return "{\"errors\":[{\"message\":\"%s\"}],\"data\":null}".formatted(message);
    }

    private List<String> tokensSentToHub() {
      return Arrays.stream(
              mockServer.retrieveRecordedRequests(
                  request().withMethod("POST").withPath(GRAPHQL_PATH)))
          .map(recorded -> recorded.getFirstHeader(HEADER_XTM_PLATFORM_TOKEN))
          .toList();
    }

    @SuppressWarnings("unchecked")
    private List<ProvisionedNewsFeedItem> createdItems() {
      ArgumentCaptor<List<ProvisionedNewsFeedItem>> items =
          (ArgumentCaptor<List<ProvisionedNewsFeedItem>>)
              (ArgumentCaptor<?>) ArgumentCaptor.forClass(List.class);
      verify(newsFeedItemService).applyProvisionedItems(items.capture(), any());
      return items.getValue();
    }

    @SuppressWarnings("unchecked")
    private Collection<String> recipientTenantIds() {
      ArgumentCaptor<Collection<String>> tenantIds =
          (ArgumentCaptor<Collection<String>>)
              (ArgumentCaptor<?>) ArgumentCaptor.forClass(Collection.class);
      verify(newsFeedItemService).applyProvisionedItems(any(), tenantIds.capture());
      return tenantIds.getValue();
    }

    @Test
    @DisplayName("Given no registration, should not call the Hub")
    void given_noRegistration_should_notCallHub() {
      // Arrange
      givenRegistrations();

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService, never()).applyProvisionedItems(any(), any());
      verifyNoRequestSentToHub();
    }

    @Test
    @DisplayName("Given a registration that lost connectivity, should not use its token")
    void given_registrationLostConnectivity_should_notUseItsToken() {
      // Arrange
      TenantXtmHubRegistration lost = registered("tenant-a", FIRST_TOKEN, now.minusDays(10));
      lost.setRegistrationStatus(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
      givenRegistrations(lost, registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(SECOND_TOKEN);
    }

    @Test
    @DisplayName("Given several valid tokens, should call the Hub once with the oldest one")
    void given_severalValidTokens_should_callHubOnceWithOldestRegistration() {
      // Arrange
      givenRegistrations(
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)),
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN);
      JsonObject body = verifySingleGraphqlPostRequestAndGetBody(graphqlPostRequestMatcher());
      assertThat(body.get("query").getAsString()).contains("consumeProvisionedNewsFeedItems");
    }

    @Test
    @DisplayName("Given the Hub payload, should create the mapped items")
    void given_hubPayload_should_createMappedItems() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(createdItems())
          .containsExactly(
              new ProvisionedNewsFeedItem(
                  "hub-1",
                  "New scenario",
                  "RESOURCE_SCENARIO",
                  List.of("phishing"),
                  "/scenarios/1",
                  Map.of("document_id", "doc-1"),
                  Instant.parse("2026-10-20T10:15:30Z"),
                  false));
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "Invalid token provided",
          "Invalid platform token provided",
          "PLATFORM_NOT_REGISTERED"
        })
    @DisplayName("Given a rejected token, should fall back to the next tenant")
    void given_rejectedToken_should_fallBackToNextTenant(String rejection) {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(FIRST_TOKEN, 200, errorResponse(rejection));
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN, SECOND_TOKEN);
    }

    @Test
    @DisplayName("Given registrations, should create the items for the registered tenants")
    void given_registrations_should_createItemsForRegisteredTenants() {
      // Arrange
      TenantXtmHubRegistration lost = registered("tenant-c", "third-token", now.minusDays(20));
      lost.setRegistrationStatus(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)),
          lost);
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(recipientTenantIds()).containsExactlyInAnyOrder("tenant-a", "tenant-b");
    }

    @Test
    @DisplayName(
        "Given the types the Hub provisions, should store them on the changed registrations")
    void given_availableTypes_should_storeThemOnChangedRegistrations() {
      // Arrange
      TenantXtmHubRegistration stale = registered("tenant-a", FIRST_TOKEN, now.minusDays(10));
      TenantXtmHubRegistration upToDate = registered("tenant-b", SECOND_TOKEN, now.minusDays(1));
      upToDate.setAvailableNewsFeedTypes(new String[] {"RESOURCE_SCENARIO", "BLOG_POST"});
      givenRegistrations(stale, upToDate);
      when(tenantXtmHubRegistrationRepository.findByTenantId("tenant-a"))
          .thenReturn(Optional.of(stale));
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          "{\"data\":{\"consumeProvisionedNewsFeedItems\":{\"news_feed_items\":[],"
              + "\"available_news_feed_types\":[\"RESOURCE_SCENARIO\",\"BLOG_POST\"]}}}");

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(stale.getAvailableNewsFeedTypes())
          .containsExactly("RESOURCE_SCENARIO", "BLOG_POST");
      verify(tenantXtmHubRegistrationRepository).save(stale);
      verify(tenantXtmHubRegistrationRepository, never()).findByTenantId("tenant-b");
      verify(newsFeedItemService).applyProvisionedItems(List.of(), Set.of("tenant-a", "tenant-b"));
    }

    @Test
    @DisplayName("Given the same types in another order, should not rewrite the registration")
    void given_sameTypesInAnotherOrder_should_notRewriteTheRegistration() {
      // Arrange
      TenantXtmHubRegistration registration =
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10));
      registration.setAvailableNewsFeedTypes(new String[] {"BLOG_POST", "RESOURCE_SCENARIO"});
      givenRegistrations(registration);
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          "{\"data\":{\"consumeProvisionedNewsFeedItems\":{\"news_feed_items\":[],"
              + "\"available_news_feed_types\":[\"RESOURCE_SCENARIO\",\"BLOG_POST\"]}}}");

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(tenantXtmHubRegistrationRepository, never()).findByTenantId(any());
      verify(tenantXtmHubRegistrationRepository, never()).save(any());
      verify(newsFeedItemService).applyProvisionedItems(List.of(), Set.of("tenant-a"));
    }

    @Test
    @DisplayName("Given a Hub that lists no type, should store that it provisions none")
    void given_hubListingNoType_should_storeNoType() {
      // Arrange
      TenantXtmHubRegistration registration =
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10));
      registration.setAvailableNewsFeedTypes(new String[] {"BLOG_POST"});
      givenRegistrations(registration);
      when(tenantXtmHubRegistrationRepository.findByTenantId("tenant-a"))
          .thenReturn(Optional.of(registration));
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          "{\"data\":{\"consumeProvisionedNewsFeedItems\":{\"news_feed_items\":[]}}}");

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(registration.getAvailableNewsFeedTypes()).isEmpty();
      verify(tenantXtmHubRegistrationRepository).save(registration);
    }

    @Test
    @DisplayName(
        "Given a registration that cannot be written, should still store the others and the items")
    void given_registrationThatCannotBeWritten_should_stillStoreOthersAndItems() {
      // Arrange
      TenantXtmHubRegistration failing = registered("tenant-a", FIRST_TOKEN, now.minusDays(10));
      TenantXtmHubRegistration other = registered("tenant-b", SECOND_TOKEN, now.minusDays(1));
      givenRegistrations(failing, other);
      when(tenantXtmHubRegistrationRepository.findByTenantId("tenant-b"))
          .thenReturn(Optional.of(other));
      doThrow(new IllegalStateException("boom"))
          .when(tenantTx)
          .execute(
              argThat(
                  ctx ->
                      ctx instanceof TxCtx.Restricted restricted
                          && restricted.tenantIds().equals(List.of("tenant-a"))),
              ArgumentMatchers.<Runnable>any());
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          "{\"data\":{\"consumeProvisionedNewsFeedItems\":{\"news_feed_items\":[],"
              + "\"available_news_feed_types\":[\"BLOG_POST\"]}}}");

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(failing.getAvailableNewsFeedTypes()).isEmpty();
      assertThat(other.getAvailableNewsFeedTypes()).containsExactly("BLOG_POST");
      verify(tenantXtmHubRegistrationRepository).save(other);
      verify(newsFeedItemService).applyProvisionedItems(List.of(), Set.of("tenant-a", "tenant-b"));
    }

    @Test
    @DisplayName("Given a registration without date, should try it after the dated ones")
    void given_registrationWithoutDate_should_tryItLast() {
      // Arrange
      givenRegistrations(
          registered("tenant-b", SECOND_TOKEN, null),
          registered("tenant-a", FIRST_TOKEN, now.minusDays(1)));
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN);
    }

    @Test
    @DisplayName("Given registrations of the same date, should try the lowest tenant id first")
    void given_sameRegistrationDate_should_tryLowestTenantIdFirst() {
      // Arrange
      LocalDateTime sameDate = now.minusDays(3);
      givenRegistrations(
          registered("tenant-b", SECOND_TOKEN, sameDate),
          registered("tenant-a", FIRST_TOKEN, sameDate));
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN);
    }

    @Test
    @DisplayName("Given a malformed item among valid ones, should skip it and keep the others")
    void given_malformedItem_should_skipItAndKeepOthers() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          """
          {"data":{"consumeProvisionedNewsFeedItems":{"news_feed_items":[
           {"id":"hub-no-title","title":null,"type":"RESOURCE_SCENARIO","tags":[],"metadata":[],
            "creation_date":"2026-10-20T10:15:30.000Z","is_deleted":false},
           {"id":"hub-bad-date","title":"Bad date","type":"RESOURCE_SCENARIO","tags":[],
            "metadata":[],"creation_date":"yesterday","is_deleted":false},
           {"title":"No id","type":"RESOURCE_SCENARIO","creation_date":"2026-10-20T10:15:30Z"},
           "not-an-object",
           %s],"available_news_feed_types":["RESOURCE_SCENARIO"]}}}
          """
              .formatted(ITEM));

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(createdItems()).extracting(ProvisionedNewsFeedItem::id).containsExactly("hub-1");
    }

    @Test
    @DisplayName("Given an item without optional fields, should map it with defaults")
    void given_itemWithoutOptionalFields_should_mapItWithDefaults() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          """
          {"data":{"consumeProvisionedNewsFeedItems":{"news_feed_items":[
           {"id":"hub-bare","title":"Bare","type":"RESOURCE_SCENARIO",
            "creation_date":"2026-10-20T10:15:30Z"},
           {"id":"hub-other-metadata","title":"Other","type":"RESOURCE_SCENARIO","tags":null,
            "metadata":[{"key":"document_id","value":"doc-1"},{"key":"url_path","value":null}],
            "creation_date":"2026-10-20T10:15:30Z","is_deleted":null}]}}}
          """);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(createdItems())
          .extracting(ProvisionedNewsFeedItem::id, ProvisionedNewsFeedItem::urlPath)
          .containsExactly(tuple("hub-bare", null), tuple("hub-other-metadata", null));
      assertThat(createdItems())
          .allSatisfy(
              item -> {
                assertThat(item.tags()).isEmpty();
                assertThat(item.deleted()).isFalse();
              });
    }

    @Test
    @DisplayName("Given a rejection sent as an error code, should fall back to the next tenant")
    void given_rejectionAsErrorCode_should_fallBackToNextTenant() {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          "{\"errors\":[{\"message\":\"Forbidden\","
              + "\"extensions\":{\"code\":\"PLATFORM_NOT_REGISTERED\"}}],\"data\":null}");
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN, SECOND_TOKEN);
    }

    @Test
    @DisplayName(
        "Given an unauthenticated answer of the Hub guard, should fall back to the next tenant")
    void given_unauthenticatedAnswer_should_fallBackToNextTenant() {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          "{\"errors\":[{\"message\":\"Unauthorized\","
              + "\"extensions\":{\"code\":\"UNAUTHENTICATED\"}}],\"data\":null}");
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN, SECOND_TOKEN);
      assertThat(createdItems()).extracting(ProvisionedNewsFeedItem::id).containsExactly("hub-1");
    }

    @Test
    @DisplayName("Given an error with an unrelated code, should stop after one attempt")
    void given_errorWithUnrelatedCode_should_stopAfterOneAttempt() {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(
          FIRST_TOKEN,
          200,
          "{\"errors\":[{\"message\":\"Boom\","
              + "\"extensions\":{\"code\":\"INTERNAL_SERVER_ERROR\"}}],\"data\":null}");
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService, never()).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN);
    }

    @Test
    @DisplayName("Given an HTTP 403, should fall back to the next tenant")
    void given_http403_should_fallBackToNextTenant() {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(FIRST_TOKEN, 403, "");
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN, SECOND_TOKEN);
    }

    @Test
    @DisplayName("Given every token rejected, should try each tenant once and return nothing")
    void given_everyTokenRejected_should_tryEachTenantOnceAndReturnNothing() {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(FIRST_TOKEN, 200, errorResponse("Invalid token provided"));
      givenHubAnswers(SECOND_TOKEN, 200, errorResponse("Invalid token provided"));

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService, never()).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN, SECOND_TOKEN);
    }

    @Test
    @DisplayName("Given every token rejected at every run, should log the error once")
    void given_everyTokenRejectedAtEveryRun_should_logTheErrorOnce() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 200, errorResponse("Invalid token provided"));
      Logger serviceLogger = (Logger) LoggerFactory.getLogger(XtmHubService.class);
      Level originalLevel = serviceLogger.getLevel();
      serviceLogger.setLevel(Level.ERROR);
      ListAppender<ILoggingEvent> logs = new ListAppender<>();
      logs.start();
      serviceLogger.addAppender(logs);
      try {
        // Act
        xtmHubService.syncNewsFeed();
        xtmHubService.syncNewsFeed();
        mockServer.reset();
        givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);
        xtmHubService.syncNewsFeed();
        mockServer.reset();
        givenHubAnswers(FIRST_TOKEN, 200, errorResponse("Invalid token provided"));
        xtmHubService.syncNewsFeed();

        // Assert: once per rejection streak, a success resets it
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .containsExactly(
                "XTM Hub rejected the registration token of every registered tenant",
                "XTM Hub rejected the registration token of every registered tenant");
      } finally {
        serviceLogger.detachAppender(logs);
        logs.stop();
        serviceLogger.setLevel(originalLevel);
      }
    }

    @Test
    @DisplayName("Given a Hub server error, should stop after one attempt")
    void given_hubServerError_should_stopAfterOneAttempt() {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(FIRST_TOKEN, 500, "");
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService, never()).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN);
    }

    @Test
    @DisplayName("Given an error unrelated to the token, should stop after one attempt")
    void given_errorUnrelatedToToken_should_stopAfterOneAttempt() {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(FIRST_TOKEN, 200, errorResponse("Something went wrong"));
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService, never()).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN);
    }

    @Test
    @DisplayName("Given an unreadable Hub response, should stop after one attempt")
    void given_unreadableHubResponse_should_stopAfterOneAttempt() {
      // Arrange
      givenRegistrations(
          registered("tenant-a", FIRST_TOKEN, now.minusDays(10)),
          registered("tenant-b", SECOND_TOKEN, now.minusDays(1)));
      givenHubAnswers(FIRST_TOKEN, 200, "not json");
      givenHubAnswers(SECOND_TOKEN, 200, ITEMS_RESPONSE);

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService, never()).applyProvisionedItems(any(), any());
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN);
    }

    @ParameterizedTest(name = "Given a {0} with a long Retry-After, should send one request only")
    @ValueSource(ints = {429, 503})
    void given_retryableStatusWithRetryAfter_should_sendOneRequestOnly(int statusCode) {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      mockServer
          .when(graphqlPostRequestMatcherWithPlatformAuth(FIRST_TOKEN, PLATFORM_ID))
          .respond(response().withStatusCode(statusCode).withHeader("Retry-After", "86400"));

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(httpClientFactory).httpClientNoRetry(XtmHubClient.NEWS_FEED_TIMEOUT);
      assertThat(tokensSentToHub()).containsExactly(FIRST_TOKEN);
      verify(newsFeedItemService, never()).applyProvisionedItems(any(), any());
    }

    @Test
    @DisplayName("Given the items cannot be created, should not fail")
    void given_itemsCannotBeCreated_should_notFail() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);
      doThrow(new IllegalStateException("database down"))
          .when(newsFeedItemService)
          .applyProvisionedItems(any(), any());

      // Act & Assert
      assertDoesNotThrow(() -> xtmHubService.syncNewsFeed());
    }

    @Test
    @DisplayName("Given the Hub items, should then clean the items older than the retention")
    void given_hubItems_should_thenCleanItemsOlderThanRetention() {
      // Arrange
      xtmHubCollectorConfig.setNewsFeedCleanupIntervalValue("30");
      xtmHubCollectorConfig.setNewsFeedCleanupIntervalUnit("days");
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);
      when(newsFeedItemService.cleanOldItems(any())).thenReturn(3);
      Instant before = Instant.now();

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      Instant after = Instant.now();
      ArgumentCaptor<Instant> cutoff = ArgumentCaptor.forClass(Instant.class);
      InOrder inOrder = inOrder(newsFeedItemService);
      inOrder.verify(newsFeedItemService).applyProvisionedItems(any(), any());
      inOrder.verify(newsFeedItemService).cleanOldItems(cutoff.capture());
      assertThat(cutoff.getValue())
          .isBetween(before.minus(30, ChronoUnit.DAYS), after.minus(30, ChronoUnit.DAYS));
    }

    @Test
    @DisplayName("Given no registration, should still clean the old items")
    void given_noRegistration_should_stillCleanOldItems() {
      // Arrange
      givenRegistrations();

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).cleanOldItems(any());
      verifyNoRequestSentToHub();
    }

    @Test
    @DisplayName("Given every token rejected, should still clean the old items")
    void given_everyTokenRejected_should_stillCleanOldItems() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 200, errorResponse("Invalid token provided"));

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).cleanOldItems(any());
      verify(newsFeedItemService, never()).applyProvisionedItems(any(), any());
    }

    @Test
    @DisplayName("Given a Hub server error, should still clean the old items")
    void given_hubServerError_should_stillCleanOldItems() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 500, "");

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).cleanOldItems(any());
    }

    @Test
    @DisplayName("Given the items cannot be applied, should still clean the old items")
    void given_itemsCannotBeApplied_should_stillCleanOldItems() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);
      doThrow(new IllegalStateException("database down"))
          .when(newsFeedItemService)
          .applyProvisionedItems(any(), any());

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService).cleanOldItems(any());
    }

    @Test
    @DisplayName("Given a retention too long to have a cutoff, should clean nothing")
    void given_retentionWithoutCutoff_should_cleanNothing() {
      // Arrange
      xtmHubCollectorConfig.setNewsFeedCleanupIntervalValue("2147483647");
      xtmHubCollectorConfig.setNewsFeedCleanupIntervalUnit("years");
      givenRegistrations();

      // Act
      xtmHubService.syncNewsFeed();

      // Assert
      verify(newsFeedItemService, never()).cleanOldItems(any());
    }

    @Test
    @DisplayName("Given the cleanup fails, should not fail")
    void given_cleanupFails_should_notFail() {
      // Arrange
      givenRegistrations(registered("tenant-a", FIRST_TOKEN, now.minusDays(10)));
      givenHubAnswers(FIRST_TOKEN, 200, ITEMS_RESPONSE);
      when(newsFeedItemService.cleanOldItems(any()))
          .thenThrow(new IllegalStateException("database down"));

      // Act & Assert
      assertDoesNotThrow(() -> xtmHubService.syncNewsFeed());
      verify(newsFeedItemService).applyProvisionedItems(any(), any());
    }
  }

  @Nested
  @DisplayName("news feed settings")
  class NewsFeedSettingsTests {

    private static final String TENANT_A = "tenant-a";
    private static final String TENANT_B = "tenant-b";

    private void givenRegistrations(
        Set<String> tenantIds, XtmHubRegistrationStatus... statusesOfTenants) {
      List<TenantXtmHubRegistration> registrations =
          Arrays.stream(statusesOfTenants)
              .map(
                  status -> {
                    TenantXtmHubRegistration registration =
                        buildRegistration(TENANT_A, "token", now.minusHours(1));
                    registration.setRegistrationStatus(status);
                    return registration;
                  })
              .toList();
      when(tenantXtmHubRegistrationRepository.findByTenantIdIn(tenantIds))
          .thenReturn(registrations);
    }

    @Test
    @DisplayName(
        "Given a tenant that lost its connectivity, should still serve the news feed but not be"
            + " connected")
    void given_lostConnectivityTenant_should_serveNewsFeedButNotBeConnected() {
      // Arrange
      givenRegistrations(Set.of(TENANT_A), XtmHubRegistrationStatus.LOST_CONNECTIVITY);

      // Act
      NewsFeedSettings settings = xtmHubService.getMyNewsFeedSettings(TxCtx.forTenant(TENANT_A));

      // Assert
      assertThat(settings.hubRegistered()).isTrue();
      assertThat(settings.hubConnected()).isFalse();
    }

    @Test
    @DisplayName("Given a registered tenant, should serve the news feed and be connected")
    void given_registeredTenant_should_serveNewsFeedAndBeConnected() {
      // Arrange
      givenRegistrations(Set.of(TENANT_A), XtmHubRegistrationStatus.REGISTERED);

      // Act
      NewsFeedSettings settings = xtmHubService.getMyNewsFeedSettings(TxCtx.forTenant(TENANT_A));

      // Assert
      assertThat(settings.hubRegistered()).isTrue();
      assertThat(settings.hubConnected()).isTrue();
    }

    @Test
    @DisplayName(
        "Given an unregistered tenant, should neither serve the news feed nor be connected")
    void given_unregisteredTenant_should_neitherServeNewsFeedNorBeConnected() {
      // Arrange
      givenRegistrations(Set.of(TENANT_A), XtmHubRegistrationStatus.UNREGISTERED);

      // Act
      NewsFeedSettings settings = xtmHubService.getMyNewsFeedSettings(TxCtx.forTenant(TENANT_A));

      // Assert
      assertThat(settings.hubRegistered()).isFalse();
      assertThat(settings.hubConnected()).isFalse();
    }

    @Test
    @DisplayName(
        "Given several tenants in scope, should read them once, and be connected when one is")
    void given_severalTenantsInScope_should_readOnceAndBeConnectedWhenOneIs() {
      // Arrange
      Set<String> scope = Set.of(TENANT_A, TENANT_B);
      givenRegistrations(
          scope, XtmHubRegistrationStatus.LOST_CONNECTIVITY, XtmHubRegistrationStatus.REGISTERED);

      // Act
      NewsFeedSettings settings =
          xtmHubService.getMyNewsFeedSettings(TxCtx.forTenants(List.of(TENANT_A, TENANT_B)));

      // Assert
      assertThat(settings.hubRegistered()).isTrue();
      assertThat(settings.hubConnected()).isTrue();
      verify(tenantXtmHubRegistrationRepository, times(1)).findByTenantIdIn(any());
    }

    @Test
    @DisplayName("Given no tenant in scope, should neither serve the news feed nor be connected")
    void given_noTenantInScope_should_neitherServeNewsFeedNorBeConnected() {
      // Act
      NewsFeedSettings settings = xtmHubService.getMyNewsFeedSettings(TxCtx.missing());

      // Assert
      assertThat(settings.hubRegistered()).isFalse();
      assertThat(settings.hubConnected()).isFalse();
      verify(tenantXtmHubRegistrationRepository, never()).findByTenantIdIn(any());
    }

    @Test
    @DisplayName("Given a registered tenant, should update the subscriptions and report the state")
    void given_registeredTenant_should_updateSubscriptions() {
      // Arrange
      givenRegistrations(Set.of(TENANT_A), XtmHubRegistrationStatus.LOST_CONNECTIVITY);
      when(newsFeedItemService.updateMySubscribedTypes(List.of()))
          .thenReturn(List.of(NewsFeedType.RESOURCE_SCENARIO));

      // Act
      NewsFeedSettings settings =
          xtmHubService.updateMyNewsFeedSettings(TxCtx.forTenant(TENANT_A), List.of());

      // Assert
      assertThat(settings.subscribedTypes()).containsExactly(NewsFeedType.RESOURCE_SCENARIO);
      assertThat(settings.hubRegistered()).isTrue();
      assertThat(settings.hubConnected()).isFalse();
    }

    @Test
    @DisplayName(
        "Given the types XTM Hub provisions, should expose the known ones of the serving tenants")
    void given_availableTypes_should_exposeKnownOnesOfServingTenants() {
      // Arrange
      TenantXtmHubRegistration serving = buildRegistration(TENANT_A, "token", now.minusHours(1));
      serving.setRegistrationStatus(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
      serving.setAvailableNewsFeedTypes(new String[] {"BLOG_POST", "RESOURCE_PLAYBOOK"});
      TenantXtmHubRegistration unregistered =
          buildRegistration(TENANT_B, "token", now.minusHours(1));
      unregistered.setRegistrationStatus(XtmHubRegistrationStatus.UNREGISTERED);
      unregistered.setAvailableNewsFeedTypes(new String[] {"RESOURCE_SCENARIO"});
      when(tenantXtmHubRegistrationRepository.findByTenantIdIn(Set.of(TENANT_A, TENANT_B)))
          .thenReturn(List.of(serving, unregistered));

      // Act
      NewsFeedSettings settings =
          xtmHubService.getMyNewsFeedSettings(TxCtx.forTenants(List.of(TENANT_A, TENANT_B)));

      // Assert
      assertThat(settings.availableTypes()).containsExactly(NewsFeedType.BLOG_POST);
    }

    @Test
    @DisplayName("Given an unregistered tenant, should forbid the update")
    void given_unregisteredTenant_should_forbidUpdate() {
      // Arrange
      givenRegistrations(Set.of(TENANT_A), XtmHubRegistrationStatus.UNREGISTERED);

      // Act & Assert
      assertThrows(
          ForbiddenException.class,
          () -> xtmHubService.updateMyNewsFeedSettings(TxCtx.forTenant(TENANT_A), List.of()));
      verify(newsFeedItemService, never()).updateMySubscribedTypes(any());
    }
  }

  @Nested
  @DisplayName("commercialModel")
  class CommercialModel {

    private TenantXtmHubRegistration givenDefaultTenantRegistration(
        XtmHubCommercialModel storedModel) {
      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, "valid-token", now.minusHours(1));
      registration.setCommercialModel(storedModel);
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      return registration;
    }

    /** Stubs MockServer with a single-tenant refresh answer carrying a raw commercialModel. */
    private void whenHubReturnsCommercialModel(String commercialModelJson) {
      mockServer
          .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
          .respond(
              response()
                  .withStatusCode(200)
                  .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
                  .withBody(
                      "{\"data\":{\"refreshPlatformRegistrationConnectivityStatusSingleTenant\":{\"status\":\"active\",\"commercialModel\":%s}}}"
                          .formatted(commercialModelJson)));
    }

    private List<String> recordedRefreshQueries() {
      return Arrays.stream(
              mockServer.retrieveRecordedRequests(
                  request().withMethod("POST").withPath(GRAPHQL_PATH)))
          .map(
              recorded ->
                  JsonParser.parseString(recorded.getBodyAsString())
                      .getAsJsonObject()
                      .get("query")
                      .getAsString())
          .toList();
    }

    @Test
    @DisplayName("Should store the commercial model returned by the single-tenant refresh")
    void given_hubReturnsSaas_should_storeCommercialModel() {
      // Arrange
      givenDefaultTenantRegistration(null);
      whenHubReturnsCommercialModel("\"SAAS\"");

      // Act
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Assert
      assertThat(recordedRefreshQueries())
          .singleElement()
          .satisfies(query -> assertThat(query).contains("status commercialModel"));
      assertThat(result.getCommercialModel()).isEqualTo(XtmHubCommercialModel.SAAS);
      assertThat(result.getRegistrationStatus()).isEqualTo(XtmHubRegistrationStatus.REGISTERED);
    }

    @ParameterizedTest(name = "commercialModel: {0}")
    @ValueSource(strings = {"null", "\"ON_PREMISE\""})
    @DisplayName(
        "Should keep the stored commercial model when the hub returns none or an unknown one")
    void given_hubReturnsNoKnownModel_should_keepStoredCommercialModel(String commercialModelJson) {
      // Arrange
      givenDefaultTenantRegistration(XtmHubCommercialModel.SAAS);
      whenHubReturnsCommercialModel(commercialModelJson);

      // Act
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Assert
      assertThat(result.getCommercialModel()).isEqualTo(XtmHubCommercialModel.SAAS);
      assertThat(result.getRegistrationStatus()).isEqualTo(XtmHubRegistrationStatus.REGISTERED);
    }

    @Test
    @DisplayName("Should keep the stored commercial model when the hub is unreachable")
    void given_hubUnreachable_should_keepStoredCommercialModel() {
      // Arrange
      givenDefaultTenantRegistration(XtmHubCommercialModel.SAAS);
      mockServer
          .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
          .respond(response().withStatusCode(502));

      // Act
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Assert
      assertThat(result.getCommercialModel()).isEqualTo(XtmHubCommercialModel.SAAS);
      assertThat(result.getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
    }

    @Test
    @DisplayName("Should store the commercial model of each tenant on the all-tenants refresh")
    void given_allTenantsRefresh_should_storeEachCommercialModel() {
      // Arrange
      TenantXtmHubRegistration saasReg =
          buildRegistration("tenant-saas", "token-1", now.minusHours(1));
      TenantXtmHubRegistration otherReg =
          buildRegistration("tenant-other", "token-2", now.minusHours(1));
      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(List.of(saasReg, otherReg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      mockServer
          .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
          .respond(
              response()
                  .withStatusCode(200)
                  .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
                  .withBody(
                      "{\"data\":{\"refreshPlatformRegistrationConnectivityStatusAllTenants\":{\"statuses\":["
                          + "{\"tenantId\":\"tenant-saas\",\"status\":\"active\",\"commercialModel\":\"SAAS\"},"
                          + "{\"tenantId\":\"tenant-other\",\"status\":\"active\",\"commercialModel\":\"OTHER\"}"
                          + "]}}}"));

      // Act
      xtmHubService.refreshConnectivityAllTenants();

      // Assert
      assertThat(recordedRefreshQueries())
          .singleElement()
          .satisfies(query -> assertThat(query).contains("tenantId status commercialModel"));
      assertThat(saasReg.getCommercialModel()).isEqualTo(XtmHubCommercialModel.SAAS);
      assertThat(otherReg.getCommercialModel()).isEqualTo(XtmHubCommercialModel.OTHER);
    }
  }

  @Nested
  @DisplayName("organizationName")
  class OrganizationName {

    private void givenDefaultTenantRegistration(String storedOrganizationName) {
      TenantXtmHubRegistration registration =
          buildRegistration(Tenant.DEFAULT_TENANT_UUID, "valid-token", now.minusHours(1));
      registration.setOrganizationName(storedOrganizationName);
      when(tenantXtmHubRegistrationRepository.findByTenantId(any()))
          .thenReturn(Optional.of(registration));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
    }

    /** Stubs MockServer with a single-tenant refresh answer carrying a raw organizationName. */
    private void whenHubReturnsOrganizationName(String organizationNameJson) {
      mockServer
          .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
          .respond(
              response()
                  .withStatusCode(200)
                  .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
                  .withBody(
                      "{\"data\":{\"refreshPlatformRegistrationConnectivityStatusSingleTenant\":{\"status\":\"active\",\"organizationName\":%s}}}"
                          .formatted(organizationNameJson)));
    }

    private List<String> recordedRefreshQueries() {
      return Arrays.stream(
              mockServer.retrieveRecordedRequests(
                  request().withMethod("POST").withPath(GRAPHQL_PATH)))
          .map(
              recorded ->
                  JsonParser.parseString(recorded.getBodyAsString())
                      .getAsJsonObject()
                      .get("query")
                      .getAsString())
          .toList();
    }

    @ParameterizedTest(name = "organizationName #{index}")
    @MethodSource("io.openaev.xtmhub.XtmHubServiceTest#organizationNames")
    @DisplayName(
        "Should store the organization name returned by the single-tenant refresh, truncated to the"
            + " column length")
    void given_hubReturnsOrganizationName_should_storeIt(String returned, String stored) {
      // Arrange
      givenDefaultTenantRegistration("Old Workspace");
      whenHubReturnsOrganizationName("\"%s\"".formatted(returned));

      // Act
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Assert
      assertThat(recordedRefreshQueries())
          .singleElement()
          .satisfies(query -> assertThat(query).contains("organizationName"));
      assertThat(result.getOrganizationName()).isEqualTo(stored);
    }

    @ParameterizedTest(name = "organizationName: {0}")
    @ValueSource(strings = {"null", "\"\"", "\" \""})
    @DisplayName("Should keep the stored organization name when the hub returns none")
    void given_hubReturnsNoOrganizationName_should_keepStoredOne(String organizationNameJson) {
      // Arrange
      givenDefaultTenantRegistration("Filigran Workspace");
      whenHubReturnsOrganizationName(organizationNameJson);

      // Act
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Assert
      assertThat(result.getOrganizationName()).isEqualTo("Filigran Workspace");
    }

    @Test
    @DisplayName("Should keep the stored organization name when the hub is unreachable")
    void given_hubUnreachable_should_keepStoredOrganizationName() {
      // Arrange
      givenDefaultTenantRegistration("Filigran Workspace");
      mockServer
          .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
          .respond(response().withStatusCode(502));

      // Act
      TenantXtmHubRegistration result = xtmHubService.refreshConnectivity(defaultTenantScope());

      // Assert
      assertThat(result.getOrganizationName()).isEqualTo("Filigran Workspace");
      assertThat(result.getRegistrationStatus())
          .isEqualTo(XtmHubRegistrationStatus.LOST_CONNECTIVITY);
    }

    @Test
    @DisplayName("Should store the organization name of each tenant on the all-tenants refresh")
    void given_allTenantsRefresh_should_storeEachOrganizationName() {
      // Arrange
      TenantXtmHubRegistration firstReg =
          buildRegistration("tenant-first", "token-1", now.minusHours(1));
      TenantXtmHubRegistration secondReg =
          buildRegistration("tenant-second", "token-2", now.minusHours(1));
      when(tenantXtmHubRegistrationRepository.findAllByTenantNotDeleted())
          .thenReturn(List.of(firstReg, secondReg));
      when(tenantXtmHubRegistrationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
      mockSettings.setPlatformId("platform-123");
      mockSettings.setPlatformVersion("1.0.0");
      when(platformSettingsService.findSettings()).thenReturn(mockSettings);
      mockServer
          .when(request().withMethod("POST").withPath(GRAPHQL_PATH))
          .respond(
              response()
                  .withStatusCode(200)
                  .withHeader(CONTENT_TYPE, APPLICATION_JSON_VALUE)
                  .withBody(
                      "{\"data\":{\"refreshPlatformRegistrationConnectivityStatusAllTenants\":{\"statuses\":["
                          + "{\"tenantId\":\"tenant-first\",\"status\":\"active\",\"organizationName\":\"First Workspace\"},"
                          + "{\"tenantId\":\"tenant-second\",\"status\":\"active\",\"organizationName\":\"Second Workspace\"}"
                          + "]}}}"));

      // Act
      xtmHubService.refreshConnectivityAllTenants();

      // Assert
      assertThat(recordedRefreshQueries())
          .singleElement()
          .satisfies(
              query ->
                  assertThat(query).contains("tenantId status commercialModel organizationName"));
      assertThat(firstReg.getOrganizationName()).isEqualTo("First Workspace");
      assertThat(secondReg.getOrganizationName()).isEqualTo("Second Workspace");
    }
  }
}
