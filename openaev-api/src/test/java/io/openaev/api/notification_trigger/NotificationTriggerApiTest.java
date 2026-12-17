package io.openaev.api.notification_trigger;

import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Capability;
import io.openaev.database.model.Filters;
import io.openaev.database.model.NotificationTrigger;
import io.openaev.database.model.NotificationTriggerEventType;
import io.openaev.database.model.NotificationTriggerPeriod;
import io.openaev.database.model.NotificationTriggerType;
import io.openaev.database.model.NotifierType;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.NotificationTriggerRepository;
import io.openaev.database.repository.NotifierRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.service.notification.NotifierService;
import io.openaev.utils.fixtures.PaginationFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utilstest.RabbitMQTestListener;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@TestInstance(PER_CLASS)
public class NotificationTriggerApiTest extends IntegrationTest {

  public static final String NOTIFICATION_TRIGGER_URI = "/api/notification-triggers";

  @Autowired private MockMvc mvc;
  @Autowired private NotificationTriggerRepository notificationTriggerRepository;
  @Autowired private NotifierService notifierService;
  @Autowired private NotifierRepository notifierRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private TenantScopedJobRunner tenantScopedJobRunner;

  @AfterEach
  void afterEach() {
    notificationTriggerRepository.deleteAll();
  }

  // Explicit tenant: notifiers is v2-active, so the built-ins are provisioned and read for a named
  // tenant, inside that tenant's scope. The test method itself holds no transaction, so a read
  // outside the runner would see no row.
  private String uiNotifierId() {
    return tenantScopedJobRunner.supplyInTenant(
        Tenant.DEFAULT_TENANT_UUID,
        () -> {
          notifierService.ensureBuiltInNotifiers(Tenant.DEFAULT_TENANT_UUID);
          return notifierRepository
              .findFirstByTenantIdAndTypeAndBuiltInTrue(Tenant.DEFAULT_TENANT_UUID, NotifierType.UI)
              .orElseThrow()
              .getId();
        });
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("A live trigger can be created, updated and deleted")
  void liveTriggerLifecycle() throws Exception {
    NotificationTriggerInput input =
        NotificationTriggerInput.builder()
            .name("Scenario watcher")
            .type(NotificationTriggerType.LIVE)
            .resourceType(ResourceType.SCENARIO)
            .eventTypes(
                List.of(NotificationTriggerEventType.CREATE, NotificationTriggerEventType.UPDATE))
            .notifierIds(List.of(uiNotifierId()))
            .build();

    String created =
        mvc.perform(
                post(NOTIFICATION_TRIGGER_URI)
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String triggerId = JsonPath.read(created, "$.notification_trigger_id");
    assertEquals("Scenario watcher", JsonPath.read(created, "$.notification_trigger_name"));
    assertEquals("LIVE", JsonPath.read(created, "$.notification_trigger_type"));
    assertEquals("SCENARIO", JsonPath.read(created, "$.notification_trigger_resource_type"));
    assertEquals(
        testUserHolder.get().getId(), JsonPath.read(created, "$.notification_trigger_owner"));

    NotificationTriggerInput update =
        NotificationTriggerInput.builder()
            .name("Scenario watcher updated")
            .type(NotificationTriggerType.LIVE)
            .resourceType(ResourceType.SCENARIO)
            .eventTypes(List.of(NotificationTriggerEventType.DELETE))
            .notifierIds(List.of(uiNotifierId()))
            .build();
    String updated =
        mvc.perform(
                put(NOTIFICATION_TRIGGER_URI + "/" + triggerId)
                    .content(asJsonString(update))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals("Scenario watcher updated", JsonPath.read(updated, "$.notification_trigger_name"));

    mvc.perform(delete(NOTIFICATION_TRIGGER_URI + "/" + triggerId).with(csrf()))
        .andExpect(status().is2xxSuccessful());
    assertFalse(notificationTriggerRepository.findById(triggerId).isPresent());
  }

  private ResultActions createLive(
      ResourceType resourceType, NotificationTriggerEventType eventType) throws Exception {
    return createLive(resourceType, List.of(eventType));
  }

  private ResultActions createLive(
      ResourceType resourceType, List<NotificationTriggerEventType> eventTypes) throws Exception {
    NotificationTriggerInput input =
        NotificationTriggerInput.builder()
            .name("Event watcher")
            .type(NotificationTriggerType.LIVE)
            .resourceType(resourceType)
            .eventTypes(eventTypes)
            .notifierIds(List.of(uiNotifierId()))
            .build();
    return mvc.perform(
        post(NOTIFICATION_TRIGGER_URI)
            .content(asJsonString(input))
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "given a payload trigger on pending approval and rejected, should accept it like revoked")
  void given_payloadApprovalEvents_should_acceptTrigger() throws Exception {
    // Act / Assert
    createLive(
            ResourceType.PAYLOAD,
            List.of(
                NotificationTriggerEventType.REVOKED,
                NotificationTriggerEventType.APPROVAL_PENDING,
                NotificationTriggerEventType.REJECTED))
        .andExpect(status().is2xxSuccessful());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "given a scenario trigger on payload rejected and payload pending approval, should accept"
          + " it like payload revoked")
  void given_scenarioApprovalEvents_should_acceptTrigger() throws Exception {
    // Act / Assert
    createLive(
            ResourceType.SCENARIO,
            List.of(
                NotificationTriggerEventType.PAYLOAD_REVOKED,
                NotificationTriggerEventType.PAYLOAD_REJECTED,
                NotificationTriggerEventType.PAYLOAD_PENDING_APPROVAL))
        .andExpect(status().is2xxSuccessful());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("given approved or superseded, should refuse the trigger: they are no longer sent")
  void given_retiredApprovalEvents_should_refuseTrigger() throws Exception {
    // Act / Assert
    createLive(ResourceType.PAYLOAD, NotificationTriggerEventType.APPROVED)
        .andExpect(status().is4xxClientError());
    createLive(ResourceType.PAYLOAD, NotificationTriggerEventType.SUPERSEDED)
        .andExpect(status().is4xxClientError());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("given a scenario approval event on a payload trigger, should refuse it")
  void given_scenarioEventOnPayloadTrigger_should_refuseTrigger() throws Exception {
    // Act / Assert
    createLive(ResourceType.PAYLOAD, NotificationTriggerEventType.PAYLOAD_REJECTED)
        .andExpect(status().is4xxClientError());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("A finding trigger sent with the former filter keys is stored with the current ones")
  void given_formerFindingFilterKeys_should_storeTheCurrentKeys() throws Exception {
    // Arrange
    NotificationTriggerInput input =
        NotificationTriggerInput.builder()
            .name("Finding watcher")
            .type(NotificationTriggerType.LIVE)
            .resourceType(ResourceType.FINDING)
            .eventTypes(List.of(NotificationTriggerEventType.CREATE))
            .filters(
                Filters.FilterGroup.builder()
                    .mode(Filters.FilterMode.and)
                    .filters(
                        List.of(
                            Filters.Filter.builder()
                                .key("finding_assets")
                                .mode(Filters.FilterMode.or)
                                .operator(Filters.FilterOperator.eq)
                                .values(List.of("asset-id"))
                                .build(),
                            Filters.Filter.builder()
                                .key("finding_users")
                                .mode(Filters.FilterMode.or)
                                .operator(Filters.FilterOperator.eq)
                                .values(List.of("user-id"))
                                .build()))
                    .build())
            .notifierIds(List.of(uiNotifierId()))
            .build();

    // Act
    String created =
        mvc.perform(
                post(NOTIFICATION_TRIGGER_URI)
                    .content(asJsonString(input))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // Assert
    assertEquals(
        List.of("finding_asset", "finding_user"),
        JsonPath.read(created, "$.notification_trigger_filters.filters[*].key"));
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("An event limited to a resource is accepted on it only")
  void given_eventLimitedToResource_should_beAcceptedOnItOnly() throws Exception {
    // Act & Assert
    createLive(ResourceType.CATALOG_SYNC, NotificationTriggerEventType.SYNC_BLOCKED)
        .andExpect(status().is2xxSuccessful());
    createLive(ResourceType.SCENARIO, NotificationTriggerEventType.SYNC_BLOCKED)
        .andExpect(status().is4xxClientError());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("A live trigger without event types is rejected")
  void liveTriggerRequiresEventTypes() throws Exception {
    NotificationTriggerInput input =
        NotificationTriggerInput.builder()
            .name("Broken trigger")
            .type(NotificationTriggerType.LIVE)
            .resourceType(ResourceType.SCENARIO)
            .eventTypes(List.of())
            .notifierIds(List.of(uiNotifierId()))
            .build();

    mvc.perform(
            post(NOTIFICATION_TRIGGER_URI)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName("A digest trigger requires composed triggers and a valid trigger time")
  void digestTriggerValidation() throws Exception {
    // No composed triggers -> rejected
    NotificationTriggerInput withoutChildren =
        NotificationTriggerInput.builder()
            .name("Empty digest")
            .type(NotificationTriggerType.DIGEST)
            .period(NotificationTriggerPeriod.DAY)
            .triggerTime("09:00")
            .notifierIds(List.of(uiNotifierId()))
            .build();
    mvc.perform(
            post(NOTIFICATION_TRIGGER_URI)
                .content(asJsonString(withoutChildren))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());

    // Create a live trigger to compose
    NotificationTriggerInput live =
        NotificationTriggerInput.builder()
            .name("Composable live")
            .type(NotificationTriggerType.LIVE)
            .resourceType(ResourceType.SCENARIO)
            .eventTypes(List.of(NotificationTriggerEventType.CREATE))
            .notifierIds(List.of(uiNotifierId()))
            .build();
    String liveResponse =
        mvc.perform(
                post(NOTIFICATION_TRIGGER_URI)
                    .content(asJsonString(live))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String liveId = JsonPath.read(liveResponse, "$.notification_trigger_id");

    // Invalid trigger time -> rejected
    NotificationTriggerInput invalidTime =
        NotificationTriggerInput.builder()
            .name("Bad time digest")
            .type(NotificationTriggerType.DIGEST)
            .period(NotificationTriggerPeriod.WEEK)
            .triggerTime("09:00") // missing the day-of-week prefix
            .childTriggerIds(List.of(liveId))
            .notifierIds(List.of(uiNotifierId()))
            .build();
    mvc.perform(
            post(NOTIFICATION_TRIGGER_URI)
                .content(asJsonString(invalidTime))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());

    // Valid digest -> created
    NotificationTriggerInput valid =
        NotificationTriggerInput.builder()
            .name("Weekly digest")
            .type(NotificationTriggerType.DIGEST)
            .period(NotificationTriggerPeriod.WEEK)
            .triggerTime("1-09:00")
            .childTriggerIds(List.of(liveId))
            .notifierIds(List.of(uiNotifierId()))
            .build();
    String digestResponse =
        mvc.perform(
                post(NOTIFICATION_TRIGGER_URI)
                    .content(asJsonString(valid))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals("DIGEST", JsonPath.read(digestResponse, "$.notification_trigger_type"));
    assertEquals(List.of(liveId), JsonPath.read(digestResponse, "$.notification_trigger_children"));
  }

  @Test
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  @DisplayName(
      "Triggers are strictly per-user: another user's trigger is invisible, even to admins")
  void triggersAreScopedToTheirOwner() throws Exception {
    // A trigger owned by another user of the same tenant
    User otherUser = userRepository.save(UserFixture.getUserWithDefaultEmail());
    NotificationTrigger otherTrigger = new NotificationTrigger();
    otherTrigger.setName("Other user's watcher");
    otherTrigger.setType(NotificationTriggerType.LIVE);
    otherTrigger.setWatchedResourceType(ResourceType.SCENARIO);
    otherTrigger.setEventTypes(List.of(NotificationTriggerEventType.CREATE));
    otherTrigger.setOwner(otherUser);
    // Attributed explicitly: nothing stamps notification_triggers, and the
    // mock user of this test belongs to the default tenant (autoJoinDefaultTenant).
    otherTrigger.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    String otherTriggerId = notificationTriggerRepository.save(otherTrigger).getId();

    // Search: the admin's self-service view never lists it
    String searchResponse =
        mvc.perform(
                post(NOTIFICATION_TRIGGER_URI + "/search")
                    .content(asJsonString(PaginationFixture.getDefault().build()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals(0, (int) JsonPath.read(searchResponse, "$.totalElements"));

    // Direct access and management are refused without disclosing existence
    mvc.perform(get(NOTIFICATION_TRIGGER_URI + "/" + otherTriggerId).with(csrf()))
        .andExpect(status().isNotFound());
    mvc.perform(delete(NOTIFICATION_TRIGGER_URI + "/" + otherTriggerId).with(csrf()))
        .andExpect(status().isNotFound());
  }

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("A non-admin user cannot target other recipients")
  void nonAdminCannotTargetOthers() throws Exception {
    NotificationTriggerInput input =
        NotificationTriggerInput.builder()
            .name("Targeting trigger")
            .type(NotificationTriggerType.LIVE)
            .resourceType(ResourceType.SCENARIO)
            .eventTypes(List.of(NotificationTriggerEventType.CREATE))
            .notifierIds(List.of(uiNotifierId()))
            .recipientUserIds(List.of("00000000-0000-0000-0000-000000000000"))
            .build();

    mvc.perform(
            post(NOTIFICATION_TRIGGER_URI)
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());
  }

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName("A user with no access to findings cannot watch findings")
  void restrictedUserCannotWatchATypeItCannotSearch() throws Exception {
    createLive(ResourceType.FINDING, NotificationTriggerEventType.CREATE)
        .andExpect(status().isForbidden());
    assertEquals(0, notificationTriggerRepository.count());
  }

  @Test
  @WithMockUser(
      withCapabilities = {Capability.ACCESS_FINDINGS},
      autoJoinDefaultTenant = true)
  @DisplayName("A user who can search findings can watch findings")
  void userWithSearchCanWatchTheType() throws Exception {
    createLive(ResourceType.FINDING, NotificationTriggerEventType.CREATE)
        .andExpect(status().is2xxSuccessful());
  }

  @Test
  @WithMockUser(autoJoinDefaultTenant = true)
  @DisplayName(
      "A restricted user can watch scenarios: what it receives is filtered per scenario it reads")
  void restrictedUserCanWatchAGrantManagedType() throws Exception {
    createLive(ResourceType.SCENARIO, NotificationTriggerEventType.CREATE)
        .andExpect(status().is2xxSuccessful());
  }
}
