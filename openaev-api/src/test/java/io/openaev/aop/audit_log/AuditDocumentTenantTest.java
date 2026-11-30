package io.openaev.aop.audit_log;

import static io.openaev.rest.channel.ChannelApi.CHANNEL_URI;
import static io.openaev.rest.tag.TagApi.TAG_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.config.ShutdownService;
import io.openaev.context.TenantContext;
import io.openaev.database.model.Capability;
import io.openaev.engine.model.log.LogEvent;
import io.openaev.rest.tag.form.TagCreateInput;
import io.openaev.service.LogService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.log.dispatcher.AuditLogTransportDispatcherUtils;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * An audit document names the tenant of the request it records: the one tenant its transaction runs
 * in. The document is built on the audit executor, off the request thread.
 *
 * <p>The caller is a member of tenants A and B and of no other tenant, and holds only the rights a
 * test grants. The thread carries no tenant when a request starts, as in production.
 */
@TestInstance(PER_CLASS)
@Transactional
@TestPropertySource(properties = {"openaev.audit-logs.transports=console"})
@WithMockUser
@DisplayName("Tenant of an audit document")
class AuditDocumentTenantTest extends IntegrationTest {

  private static final String TENANT_IDS_HEADER = "X-Tenant-Ids";
  private static final String TENANT_TAG_URI = "/api/tenants/{tenantId}/tags";

  @Autowired private MockMvc mvc;
  @Autowired private TenantIsolationTestHelper tenantHelper;

  @MockitoSpyBean private AuditLogger auditLogger;
  @MockitoSpyBean private LogService logService;
  @MockitoSpyBean private AuditLogTransportDispatcherUtils dispatcher;
  @MockitoSpyBean private ShutdownService shutdownService;

  private String tenantA;
  private String tenantB;

  @BeforeEach
  void setUp() throws Exception {
    reset(auditLogger, logService, dispatcher, shutdownService);
    doReturn(true).when(auditLogger).isAuditLoggingEnabled();
    doReturn(true).when(logService).isEnabled();
    doNothing().when(shutdownService).initiateShutdown();
    tenantA = tenantHelper.createTenantWithCurrentUser("audit-tenant-a").getId();
    tenantB = tenantHelper.createTenantWithCurrentUser("audit-tenant-b").getId();
  }

  @AfterEach
  void clearAmbientTenant() {
    TenantContext.clearCurrentTenant();
  }

  @Nested
  @DisplayName("A write")
  class Write {

    @Test
    @DisplayName("given the right only in B should stamp B when the header selects B")
    void given_rightOnlyInB_should_stampBWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantB, Capability.MANAGE_TAGS);

      // Act
      mvc.perform(noTenantOnThread(createTag(TAG_URI)).header(TENANT_IDS_HEADER, tenantB))
          .andExpect(status().isOk());

      // Assert
      assertThat(auditedTenant()).isEqualTo(tenantB);
    }

    @Test
    @DisplayName("given the right only in B should stamp B on B's route")
    void given_rightOnlyInB_should_stampBOnBRoute() throws Exception {
      // Arrange
      grant(tenantB, Capability.MANAGE_TAGS);

      // Act
      mvc.perform(noTenantOnThread(createTag(TENANT_TAG_URI.replace("{tenantId}", tenantB))))
          .andExpect(status().isOk());

      // Assert
      assertThat(auditedTenant()).isEqualTo(tenantB);
    }
  }

  @Nested
  @DisplayName("A refusal")
  class Refusal {

    @Test
    @DisplayName("given the right only in A should stamp B on a refusal when the header selects B")
    void given_rightOnlyInA_should_stampBOnRefusalWhenHeaderSelectsB() throws Exception {
      // Arrange
      grant(tenantA, Capability.ACCESS_CHANNELS);

      // Act
      mvc.perform(noTenantOnThread(get(CHANNEL_URI)).header(TENANT_IDS_HEADER, tenantB))
          .andExpect(status().isForbidden());

      // Assert
      assertThat(auditedTenant()).isEqualTo(tenantB);
    }
  }

  @Nested
  @DisplayName("A request whose scope holds several tenants")
  class SeveralTenants {

    @Test
    @DisplayName("given a scope of A and B should name no tenant on a refusal")
    void given_scopeOfAAndB_should_nameNoTenantOnRefusal() throws Exception {
      // Arrange
      grant(tenantB, Capability.ACCESS_CHANNELS);

      // Act
      mvc.perform(
              noTenantOnThread(get(CHANNEL_URI)).header(TENANT_IDS_HEADER, tenantA + "," + tenantB))
          .andExpect(status().isForbidden());

      // Assert
      assertThat(auditedTenant()).isNull();
    }
  }

  // -- HELPERS --

  private String auditedTenant() {
    ArgumentCaptor<LogEvent> documents = ArgumentCaptor.forClass(LogEvent.class);
    verify(dispatcher, timeout(5000)).dispatch(documents.capture(), any());
    return documents.getValue().getTenantId();
  }

  /**
   * A request on the route that names no tenant in the thread. The fixtures leave a tenant on the
   * test thread; production starts a request with none.
   */
  private MockHttpServletRequestBuilder noTenantOnThread(MockHttpServletRequestBuilder request) {
    TenantContext.clearCurrentTenant();
    assertThat(TenantContext.hasCurrentTenant()).as("precondition: no ambient tenant").isFalse();
    return request;
  }

  private MockHttpServletRequestBuilder createTag(String uri) {
    TagCreateInput input = new TagCreateInput();
    input.setName("audit-tenant-" + UUID.randomUUID());
    input.setColor("#000000");
    return post(uri)
        .contentType(MediaType.APPLICATION_JSON)
        .content(asJsonString(input))
        .with(csrf());
  }

  private void grant(String tenantId, Capability capability) {
    tenantHelper.grantCapabilitiesInTenant(tenantId, Set.of(capability));
  }
}
