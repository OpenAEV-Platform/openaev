package io.openaev.api.notifier;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Notifier;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.NotifierRepository;
import io.openaev.notification.engine.NotificationDispatchService;
import io.openaev.notification.engine.NotificationTemplate;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RabbitMQTestListener;
import io.openaev.utilstest.RowTenantScope;
import jakarta.persistence.EntityManagerFactory;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.hibernate.engine.spi.SessionImplementor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Notifier CRUD through the API. Methods that create a notifier, or that rely on the list endpoint
 * lazily provisioning the built-ins, carry {@code autoJoinDefaultTenant = true}: since notifiers
 * went v2-active those endpoints attribute the row from the request scope, and a mock user with no
 * tenant membership resolves no single tenant. Per-method on purpose - a class-level membership
 * would defeat the ambiguous-selector assertions elsewhere.
 */
@SpringBootTest
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@TestInstance(PER_CLASS)
public class NotifierApiTest extends IntegrationTest {

  public static final String NOTIFIER_URI = "/api/notifiers";

  @Autowired private MockMvc mvc;
  @Autowired private NotifierRepository notifierRepository;
  @Autowired private RowTenantScope rowTenantScope;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private EntityManagerFactory entityManagerFactory;
  @MockitoSpyBean private NotificationDispatchService notificationDispatchService;

  @AfterEach
  void afterEach() {
    tenantTx.execute(
        TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID), () -> notifierRepository.deleteAll());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("Listing notifiers seeds and returns the built-in UI and email notifiers")
  void listNotifiersSeedsBuiltIns() throws Exception {
    String response =
        mvc.perform(get(NOTIFIER_URI).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    List<String> types = JsonPath.read(response, "$[*].notifier_type");
    assertTrue(types.contains("UI"));
    assertTrue(types.contains("EMAIL"));
    List<Boolean> builtIns =
        JsonPath.read(response, "$[?(@.notifier_type == 'UI')].notifier_built_in");
    assertTrue(builtIns.stream().allMatch(Boolean::booleanValue));
  }

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("A plain user can list notifiers but does not receive their configuration")
  void plainUserDoesNotSeeNotifierConfiguration() throws Exception {
    seedWebhookNotifierWithSecret();

    String response =
        mvc.perform(get(NOTIFIER_URI).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    List<String> names = JsonPath.read(response, "$[*].notifier_name");
    assertTrue(names.contains("Secret webhook"));
    assertFalse(response.contains("secret-token"));
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.ACCESS_TENANT_SETTINGS},
      autoJoinDefaultTenant = true)
  @DisplayName("A user with the tenant settings capability receives notifier configurations")
  void tenantSettingsUserSeesNotifierConfiguration() throws Exception {
    seedWebhookNotifierWithSecret();

    String response =
        mvc.perform(get(NOTIFIER_URI).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertTrue(response.contains("secret-token"));
  }

  @Nested
  @DisplayName("Templates")
  class Templates {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("An email notifier with the supported placeholders is saved")
    void given_supportedPlaceholders_should_saveTheNotifier() throws Exception {
      // Arrange
      NotifierInput input =
          emailNotifier(
              "[OpenAEV] ${notification_name}",
              "<p>${user_name}, ${notification_type} on ${platform_url}</p>${content}");

      // Act & Assert
      postNotifier(input).andExpect(status().is2xxSuccessful());
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A body template with a directive is rejected")
    void given_directiveInBody_should_rejectTheNotifier() throws Exception {
      // Arrange
      NotifierInput input = emailNotifier(null, "<#list content as group>${group.title}</#list>");

      // Act & Assert
      postNotifier(input).andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A subject template with an unsupported placeholder is rejected")
    void given_unsupportedPlaceholderInSubject_should_rejectTheNotifier() throws Exception {
      // Arrange
      NotifierInput input = emailNotifier("${user.email}", null);

      // Act & Assert
      postNotifier(input).andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A webhook body template longer than the limit is rejected")
    void given_tooLongWebhookTemplate_should_rejectTheNotifier() throws Exception {
      // Arrange
      NotifierInput input =
          NotifierInput.builder()
              .name("Long webhook")
              .type(NotifierType.WEBHOOK)
              .configuration(
                  Map.of(
                      "url",
                      "https://example.org/webhook",
                      "template",
                      "x".repeat(NotificationTemplate.MAX_BODY_LENGTH + 1)))
              .build();

      // Act & Assert
      postNotifier(input).andExpect(status().isBadRequest());
    }

    private NotifierInput emailNotifier(String subject, String template) {
      Map<String, Object> configuration = new HashMap<>();
      if (subject != null) {
        configuration.put("subject", subject);
      }
      if (template != null) {
        configuration.put("template", template);
      }
      return NotifierInput.builder()
          .name("Templated email")
          .type(NotifierType.EMAIL)
          .configuration(configuration)
          .build();
    }

    private ResultActions postNotifier(NotifierInput input) throws Exception {
      return mvc.perform(
          post(NOTIFIER_URI)
              .content(asJsonString(input))
              .contentType(MediaType.APPLICATION_JSON)
              .accept(MediaType.APPLICATION_JSON)
              .with(csrf()));
    }
  }

  private Notifier seedWebhookNotifierWithSecret() {
    Notifier webhook = new Notifier();
    webhook.setName("Secret webhook");
    webhook.setType(NotifierType.WEBHOOK);
    webhook.setConfiguration(Map.of("url", "https://hooks.example.org/secret-token"));
    webhook.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    rowTenantScope.write(Tenant.DEFAULT_TENANT_UUID, () -> notifierRepository.save(webhook));
    return webhook;
  }

  @Nested
  @DisplayName("Test endpoint")
  class TestEndpoint {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("Dispatching a test notification does not hold a database connection")
    void given_notifier_should_dispatch_test_without_holding_a_database_connection()
        throws Exception {
      // Arrange
      String notifierId = seedWebhookNotifierWithSecret().getId();
      AtomicReference<Boolean> connectionHeld = new AtomicReference<>();
      AtomicReference<Thread> dispatchThread = new AtomicReference<>();
      CountDownLatch dispatched = new CountDownLatch(1);
      doAnswer(
              invocation -> {
                dispatchThread.set(Thread.currentThread());
                connectionHeld.set(currentThreadHoldsConnection());
                dispatched.countDown();
                return null;
              })
          .when(notificationDispatchService)
          .dispatch(any(), any(), any(), any());

      // Act
      mvc.perform(post(NOTIFIER_URI + "/" + notifierId + "/test").with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      assertTrue(dispatched.await(10, TimeUnit.SECONDS));
      assertNotEquals(Thread.currentThread(), dispatchThread.get());
      assertEquals(Boolean.FALSE, connectionHeld.get());
    }

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("A test sent while the test queue is full is refused to its caller")
    void given_fullTestQueue_should_answerTooManyRequests() throws Exception {
      // Arrange
      String notifierId = seedWebhookNotifierWithSecret().getId();
      CountDownLatch release = new CountDownLatch(1);
      doAnswer(
              invocation -> {
                release.await(30, TimeUnit.SECONDS);
                return null;
              })
          .when(notificationDispatchService)
          .dispatch(any(), any(), any(), any());
      // Two tests run and twenty wait
      int accepted = 22;

      try {
        for (int i = 0; i < accepted; i++) {
          mvc.perform(post(NOTIFIER_URI + "/" + notifierId + "/test").with(csrf()))
              .andExpect(status().is2xxSuccessful());
        }

        // Act & Assert
        mvc.perform(post(NOTIFIER_URI + "/" + notifierId + "/test").with(csrf()))
            .andExpect(status().isTooManyRequests());
      } finally {
        release.countDown();
      }
      // Every accepted test has run before the next test starts
      verify(notificationDispatchService, timeout(30_000).times(accepted))
          .dispatch(any(), any(), any(), any());
    }
  }

  // Dispatch is blocking I/O (webhook, SMTP): no session bound to its thread may hold a physical
  // connection while it runs.
  private boolean currentThreadHoldsConnection() {
    EntityManagerHolder holder =
        (EntityManagerHolder) TransactionSynchronizationManager.getResource(entityManagerFactory);
    return holder != null
        && holder
            .getEntityManager()
            .unwrap(SessionImplementor.class)
            .getJdbcCoordinator()
            .getLogicalConnection()
            .isPhysicallyConnected();
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("A webhook notifier can be created, updated and deleted")
  void webhookNotifierLifecycle() throws Exception {
    NotifierInput input =
        NotifierInput.builder()
            .name("Teams webhook")
            .description("Sample webhook")
            .type(NotifierType.WEBHOOK)
            .configuration(
                Map.of(
                    "url", "https://example.org/webhook",
                    "verb", "POST"))
            .build();

    String created =
        mvc.perform(
                post(NOTIFIER_URI)
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String notifierId = JsonPath.read(created, "$.notifier_id");
    assertEquals("Teams webhook", JsonPath.read(created, "$.notifier_name"));
    assertEquals("WEBHOOK", JsonPath.read(created, "$.notifier_type"));
    assertFalse((Boolean) JsonPath.read(created, "$.notifier_built_in"));

    NotifierInput update =
        NotifierInput.builder()
            .name("Teams webhook updated")
            .type(NotifierType.WEBHOOK)
            .configuration(Map.of("url", "https://example.org/webhook2"))
            .build();
    String updated =
        mvc.perform(
                put(NOTIFIER_URI + "/" + notifierId)
                    .content(asJsonString(update))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals("Teams webhook updated", JsonPath.read(updated, "$.notifier_name"));

    mvc.perform(delete(NOTIFIER_URI + "/" + notifierId).with(csrf()))
        .andExpect(status().is2xxSuccessful());
    assertFalse(
        tenantTx
            .execute(
                TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
                () -> notifierRepository.findById(notifierId))
            .isPresent());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("A webhook notifier without a valid http(s) url is rejected")
  void webhookNotifierRequiresValidUrl() throws Exception {
    NotifierInput input =
        NotifierInput.builder()
            .name("Broken webhook")
            .type(NotifierType.WEBHOOK)
            .configuration(Map.of("url", "ftp://example.org"))
            .build();

    mvc.perform(
            post(NOTIFIER_URI)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("A UI notifier cannot be created: the user interface notifier is built-in only")
  void uiNotifierCannotBeCreated() throws Exception {
    NotifierInput input = NotifierInput.builder().name("Custom UI").type(NotifierType.UI).build();

    mvc.perform(
            post(NOTIFIER_URI)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("Built-in notifiers cannot be modified or deleted")
  void builtInNotifiersAreReadOnly() throws Exception {
    // Seed built-ins through the list endpoint
    mvc.perform(get(NOTIFIER_URI).accept(MediaType.APPLICATION_JSON))
        .andExpect(status().is2xxSuccessful());
    String builtInId =
        tenantTx.execute(
            TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID),
            () -> notifierRepository.findAll().iterator().next().getId());

    NotifierInput update = NotifierInput.builder().name("Hacked").type(NotifierType.UI).build();
    int updateStatus =
        mvc.perform(
                put(NOTIFIER_URI + "/" + builtInId)
                    .content(asJsonString(update))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();
    assertTrue(updateStatus >= 400);

    int deleteStatus =
        mvc.perform(delete(NOTIFIER_URI + "/" + builtInId).with(csrf()))
            .andReturn()
            .getResponse()
            .getStatus();
    assertTrue(deleteStatus >= 400);
  }
}
