package io.openaev.api.threat_arsenal;

import static io.openaev.api.threat_arsenal.ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.threat_arsenal.dto.PayloadDraftInput;
import io.openaev.api.threat_arsenal.dto.PayloadDraftRenameInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionCreateInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionUpdateInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalRejectInput;
import io.openaev.database.model.*;
import io.openaev.integration.impl.injectors.openaev.OpenaevInjectorIntegrationFactory;
import io.openaev.service.payload_approval.PayloadApprovalChanged;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.*;
import org.hibernate.Session;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@RecordApplicationEvents
@WithMockUser(isAdmin = true)
@DisplayName("Threat Arsenal payload drafts")
class ThreatArsenalDraftApiTest extends IntegrationTest {

  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private MockMvc mvc;
  @Autowired private ApplicationEvents applicationEvents;
  @Autowired private ObjectMapper mapper;
  @Autowired private DomainComposer domainComposer;
  @Autowired private UserComposer userComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;

  private Authentication author;
  private Authentication approver;
  private Authentication reader;

  @BeforeEach
  void beforeEach() throws Exception {
    builtinConnectorRegistration.register(
        openaevInjectorIntegrationFactory, Tenant.DEFAULT_TENANT_UUID);
    domainComposer.reset();
    injectorContractComposer.reset();
    tenantRepository.addUserToTenant(testUserHolder.get().getId(), Tenant.DEFAULT_TENANT_UUID);
    author =
        buildAuthenticationToken(
            userWith(
                "Author", Capability.ACCESS_THREAT_ARSENALS, Capability.MANAGE_THREAT_ARSENALS));
    approver =
        buildAuthenticationToken(
            userWith(
                "Approver",
                Capability.ACCESS_THREAT_ARSENALS,
                Capability.MANAGE_THREAT_ARSENALS,
                Capability.APPROVE_THREAT_ARSENALS));
    reader = buildAuthenticationToken(userWith("Reader", Capability.ACCESS_THREAT_ARSENALS));
  }

  private User userWith(String firstName, Capability... capabilities) {
    User user =
        userComposer
            .forUser(
                UserFixture.getUser(firstName, "User", UUID.randomUUID() + "@unittests.invalid"))
            .withGroup(
                tenantGroupComposer
                    .forGroup(TenantGroupFixture.getGroup())
                    .withRole(
                        tenantRoleComposer.forRole(
                            TenantRoleFixture.getRole(new HashSet<>(Set.of(capabilities))))))
            .persist()
            .get();
    tenantRepository.addUserToTenant(user.getId(), Tenant.DEFAULT_TENANT_UUID);
    tenantMembershipCacheManager.evict(user.getId(), Tenant.DEFAULT_TENANT_UUID);
    return user;
  }

  private String url(String suffix) {
    return tenantUri(TENANT_THREAT_ARSENAL_URL) + suffix;
  }

  private String body(ResultActions result) throws Exception {
    return result.andReturn().getResponse().getContentAsString();
  }

  /** Creates a command action as the given user and returns its action id. */
  private String createAction(Authentication as) throws Exception {
    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    ThreatArsenalActionCreateInput input =
        ThreatArsenalInputFixture.createDefaultCommandLineAction(
            List.of(domain.getId()), "Draft action " + UUID.randomUUID());
    String response =
        body(
            mvc.perform(
                    post(url(""))
                        .with(authentication(as))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(asJsonString(input)))
                .andExpect(status().is2xxSuccessful()));
    return JsonPath.read(response, "$.injector_contract_id");
  }

  private String detail(String actionId) throws Exception {
    return body(mvc.perform(get(url("/" + actionId))).andExpect(status().isOk()));
  }

  private String approvalStatus(String actionId) throws Exception {
    return JsonPath.read(detail(actionId), "$.action_approval_status");
  }

  private ThreatArsenalActionUpdateInput update(String actionId, String content) throws Exception {
    return edit(JsonPath.read(detail(actionId), "$.action_labels.en"), null, content);
  }

  private ThreatArsenalActionUpdateInput edit(String name, String description, String content) {
    return new ThreatArsenalActionUpdateInput(
        name,
        new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
        description,
        "bash",
        content,
        Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
        new BaseInjectExpectation.EXPECTATION_TYPE[] {},
        Collections.emptyMap(),
        null,
        null,
        null,
        Collections.emptyList(),
        Collections.emptyList(),
        null,
        null,
        Collections.emptyList(),
        Collections.emptyList(),
        null,
        null,
        List.of());
  }

  private String updateAs(Authentication as, String actionId, ThreatArsenalActionUpdateInput input)
      throws Exception {
    return JsonPath.read(
        body(
            mvc.perform(
                    put(url("/" + actionId))
                        .with(authentication(as))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(asJsonString(input)))
                .andExpect(status().is2xxSuccessful())),
        "$.injector_contract_id");
  }

  private PayloadDraftInput draftContent(String command) {
    return new PayloadDraftInput(mapper.createObjectNode().put("action_content", command));
  }

  private ResultActions createDraftAs(Authentication as, String actionId, String command)
      throws Exception {
    return mvc.perform(
        post(url("/" + actionId + "/drafts"))
            .with(authentication(as))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(draftContent(command))));
  }

  private String createDraft(Authentication as, String actionId, String command) throws Exception {
    return JsonPath.read(
        body(createDraftAs(as, actionId, command).andExpect(status().isOk())), "$.draft_id");
  }

  private String publish(
      Authentication as, String actionId, String draftId, ThreatArsenalActionUpdateInput input)
      throws Exception {
    return JsonPath.read(
        body(
            mvc.perform(
                    post(url("/" + actionId + "/drafts/" + draftId + "/publish"))
                        .with(authentication(as))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(asJsonString(input)))
                .andExpect(status().isOk())),
        "$.injector_contract_id");
  }

  private String drafts(String actionId) throws Exception {
    return body(mvc.perform(get(url("/" + actionId + "/drafts"))).andExpect(status().isOk()));
  }

  private List<String> versions(String actionId) throws Exception {
    return JsonPath.read(
        body(mvc.perform(get(url("/" + actionId + "/versions"))).andExpect(status().isOk())),
        "$[*].payload_version");
  }

  private String history(String actionId) throws Exception {
    return body(mvc.perform(get(url("/" + actionId + "/history"))).andExpect(status().isOk()));
  }

  private void reject(String actionId) throws Exception {
    mvc.perform(
            post(url("/" + actionId + "/reject"))
                .with(authentication(approver))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(new ThreatArsenalRejectInput("Deletes system logs"))))
        .andExpect(status().isOk());
  }

  @Nested
  @DisplayName("Saving a draft")
  class Saving {

    @Test
    @DisplayName("a draft is saved as often as needed and never adds a version")
    void given_savedDraft_should_notAddVersion() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      String draftId = createDraft(author, actionId, "echo first");

      // Act
      String saved =
          body(
              mvc.perform(
                      put(url("/" + actionId + "/drafts/" + draftId))
                          .with(authentication(author))
                          .with(csrf())
                          .contentType(MediaType.APPLICATION_JSON)
                          .content(asJsonString(draftContent("echo second"))))
                  .andExpect(status().isOk()));

      // Assert
      assertThat((String) JsonPath.read(saved, "$.draft_content.action_content"))
          .isEqualTo("echo second");
      assertThat(versions(actionId)).hasSize(1);
      String list = drafts(actionId);
      assertThat((List<String>) JsonPath.read(list, "$[*].draft_id")).containsExactly(draftId);
      assertThat((String) JsonPath.read(list, "$[0].draft_source_version")).isEqualTo("1.0.0");
      assertThat((String) JsonPath.read(list, "$[0].draft_source_action_id")).isEqualTo(actionId);
      assertThat((Boolean) JsonPath.read(list, "$[0].draft_rework")).isFalse();
      assertThat((String) JsonPath.read(list, "$[0].draft_updated_by")).isEqualTo("Author User");
      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("everyone who can update the action sees its drafts, a reader cannot write one")
    void given_reader_should_beForbiddenToWriteDrafts() throws Exception {
      // Arrange
      String actionId = createAction(approver);

      // Act / Assert
      createDraftAs(reader, actionId, "echo nope").andExpect(status().isForbidden());
      String draftId = createDraft(author, actionId, "echo shared");
      assertThat((List<String>) JsonPath.read(drafts(actionId), "$[*].draft_id"))
          .containsExactly(draftId);
    }

    @Test
    @DisplayName("a draft of another action is not found")
    void given_draftOfAnotherAction_should_beNotFound() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      String otherActionId = createAction(approver);
      String draftId = createDraft(approver, otherActionId, "echo other");

      // Act / Assert
      mvc.perform(
              put(url("/" + actionId + "/drafts/" + draftId))
                  .with(authentication(approver))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(draftContent("echo hijack"))))
          .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("a discarded draft is gone, the versions are unchanged and the history says so")
    void given_discardedDraft_should_keepVersions() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      String draftId = createDraft(author, actionId, "echo dropped");

      // Act
      mvc.perform(
              delete(url("/" + actionId + "/drafts/" + draftId))
                  .with(authentication(author))
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      assertThat((List<String>) JsonPath.read(drafts(actionId), "$[*]")).isEmpty();
      assertThat(versions(actionId)).containsExactly("1.0.0");
      assertThat((List<String>) JsonPath.read(history(actionId), "$[*].content_history_action"))
          .contains("DRAFT_CREATE", "DRAFT_DISCARD");
    }
  }

  private ResultActions createNamedDraftAs(
      Authentication as, String actionId, String command, String name) throws Exception {
    return mvc.perform(
        post(url("/" + actionId + "/drafts"))
            .with(authentication(as))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                asJsonString(
                    new PayloadDraftInput(
                        mapper.createObjectNode().put("action_content", command), name))));
  }

  private ResultActions renameAs(Authentication as, String actionId, String draftId, String name)
      throws Exception {
    return mvc.perform(
        put(url("/" + actionId + "/drafts/" + draftId + "/name"))
            .with(authentication(as))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(new PayloadDraftRenameInput(name))));
  }

  @Nested
  @DisplayName("Naming a draft")
  class Naming {

    @Test
    @DisplayName("a draft started with a name keeps it, trimmed")
    void given_namedDraft_should_keepName() throws Exception {
      // Arrange
      String actionId = createAction(approver);

      // Act
      String created =
          body(
              createNamedDraftAs(author, actionId, "echo named", "  Fix the cleanup ")
                  .andExpect(status().isOk()));

      // Assert
      assertThat((String) JsonPath.read(created, "$.draft_name")).isEqualTo("Fix the cleanup");
      assertThat((List<String>) JsonPath.read(drafts(actionId), "$[*].draft_name"))
          .containsExactly("Fix the cleanup");
    }

    @Test
    @DisplayName("a draft started without a name gets the next free \"Draft N from vX\"")
    void given_unnamedDrafts_should_getDistinctDefaultNames() throws Exception {
      // Arrange
      String actionId = createAction(approver);

      // Act
      createDraft(author, actionId, "echo one");
      createDraft(author, actionId, "echo two");

      // Assert
      assertThat((List<String>) JsonPath.read(drafts(actionId), "$[*].draft_name"))
          .containsExactlyInAnyOrder("Draft from v1.0.0", "Draft 2 from v1.0.0");
    }

    @Test
    @DisplayName("a name another draft of the action has is refused, case ignored")
    void given_takenName_should_beRefused() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      createNamedDraftAs(author, actionId, "echo one", "Fix the cleanup")
          .andExpect(status().isOk());

      // Act
      String refused =
          body(
              createNamedDraftAs(author, actionId, "echo two", "FIX THE CLEANUP")
                  .andExpect(status().isBadRequest()));

      // Assert
      assertThat(refused).contains("already named");
      assertThat((List<String>) JsonPath.read(drafts(actionId), "$[*]")).hasSize(1);
    }

    @Test
    @DisplayName("the same name is free on another action")
    void given_sameNameOnAnotherAction_should_beAccepted() throws Exception {
      // Arrange
      String first = createAction(approver);
      String second = createAction(approver);
      createNamedDraftAs(author, first, "echo one", "Fix the cleanup").andExpect(status().isOk());

      // Act / Assert
      createNamedDraftAs(author, second, "echo two", "Fix the cleanup").andExpect(status().isOk());
    }

    @Test
    @DisplayName("a draft is renamed, and keeping its own name is not a clash")
    void given_rename_should_changeName() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      String draftId = createDraft(author, actionId, "echo one");

      // Act
      String renamed =
          body(renameAs(author, actionId, draftId, "Fix the cleanup").andExpect(status().isOk()));
      renameAs(author, actionId, draftId, "fix the CLEANUP").andExpect(status().isOk());

      // Assert
      assertThat((String) JsonPath.read(renamed, "$.draft_name")).isEqualTo("Fix the cleanup");
      assertThat((List<String>) JsonPath.read(drafts(actionId), "$[*].draft_name"))
          .containsExactly("fix the CLEANUP");
    }

    @Test
    @DisplayName("renaming to another draft's name, or to nothing, is refused")
    void given_renameToTakenOrBlankName_should_beRefused() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      createNamedDraftAs(author, actionId, "echo one", "Fix the cleanup")
          .andExpect(status().isOk());
      String draftId = createDraft(author, actionId, "echo two");

      // Act / Assert
      renameAs(author, actionId, draftId, "Fix the cleanup").andExpect(status().isBadRequest());
      renameAs(author, actionId, draftId, "  ").andExpect(status().isBadRequest());
      assertThat((List<String>) JsonPath.read(drafts(actionId), "$[*].draft_name"))
          .containsExactlyInAnyOrder("Fix the cleanup", "Draft from v1.0.0");
    }

    @Test
    @DisplayName("a reader cannot rename a draft")
    void given_reader_should_beForbiddenToRename() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      String draftId = createDraft(author, actionId, "echo one");

      // Act / Assert
      renameAs(reader, actionId, draftId, "Mine now").andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("the history names the draft started and the draft discarded")
    void given_namedDraftDiscarded_should_nameItInHistory() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      String draftId =
          JsonPath.read(
              body(
                  createNamedDraftAs(author, actionId, "echo one", "Fix the cleanup")
                      .andExpect(status().isOk())),
              "$.draft_id");

      // Act
      mvc.perform(
              delete(url("/" + actionId + "/drafts/" + draftId))
                  .with(authentication(author))
                  .with(csrf()))
          .andExpect(status().isOk());

      // Assert
      assertThat(
              (List<String>)
                  JsonPath.read(
                      history(actionId),
                      "$[?(@.content_history_action in ['DRAFT_CREATE','DRAFT_DISCARD'])]"
                          + ".content_history_details.draft_name"))
          .containsExactlyInAnyOrder("Fix the cleanup", "Fix the cleanup");
    }

    @Test
    @DisplayName("a new action's draft is named after the action")
    void given_newActionDraft_should_beNamedAfterAction() throws Exception {
      // Act
      createNewActionDraft(author, "Exfiltrate a file");

      // Assert
      assertThat(
              (List<String>)
                  JsonPath.read(
                      newActionDrafts(author),
                      "$[?(@.draft_content.action_name == 'Exfiltrate a file')].draft_name"))
          .containsExactly("Exfiltrate a file");
    }
  }

  @Nested
  @DisplayName("Publishing a draft")
  class Publishing {

    @Test
    @DisplayName(
        "an approver publishes a draft of an older version: a new usable version after the"
            + " highest, its history keeps the version it came from")
    void given_approverPublishesDraftOfOlderVersion_should_addApprovedVersion() throws Exception {
      // Arrange
      String v1 = createAction(approver);
      String v2 = updateAs(approver, v1, update(v1, "echo second version"));
      String draftId = createDraft(approver, v1, "echo from the first");

      // Act
      String published = publish(approver, v1, draftId, update(v1, "echo from the first"));

      // Assert
      assertThat(published).isNotIn(v1, v2);
      assertThat(approvalStatus(published)).isEqualTo("APPROVED");
      assertThat(versions(v1)).hasSize(3);
      assertThat((List<String>) JsonPath.read(drafts(v1), "$[*]")).isEmpty();
      String history = history(published);
      List<String> fromDraft =
          JsonPath.read(
              history,
              "$[?(@.content_history_action == 'UPDATE' && @.content_history_details.draft =="
                  + " true)].content_history_from_version");
      assertThat(fromDraft).containsExactly("1.0.0");
    }

    @Test
    @DisplayName("an author's published draft waits for approval, the approved version stays")
    void given_authorPublishesDraft_should_bePending() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      String draftId = createDraft(author, actionId, "echo by the author");

      // Act
      String published = publish(author, actionId, draftId, update(actionId, "echo by the author"));

      // Assert
      assertThat(published).isNotEqualTo(actionId);
      assertThat(approvalStatus(published)).isEqualTo("PENDING");
      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");
    }
  }

  @Nested
  @DisplayName("Fixing a rejected version")
  class Rework {

    @Test
    @DisplayName(
        "a rejected version fixed in a draft is sent again under the same number, pending again")
    void given_rejectedVersion_should_beSentAgainUnderSameNumber() throws Exception {
      // Arrange
      String actionId = createAction(author);
      reject(actionId);
      String draft = body(createDraftAs(author, actionId, "echo fixed").andExpect(status().isOk()));
      assertThat((Boolean) JsonPath.read(draft, "$.draft_rework")).isTrue();
      String draftId = JsonPath.read(draft, "$.draft_id");

      // Act
      String published = publish(author, actionId, draftId, update(actionId, "echo fixed"));

      // Assert
      assertThat(published).isEqualTo(actionId);
      assertThat(versions(actionId)).containsExactly("1.0.0");
      assertThat(approvalStatus(actionId)).isEqualTo("PENDING");
      assertThat((String) JsonPath.read(detail(actionId), "$.command_content"))
          .isEqualTo("echo fixed");
      assertThat((List<String>) JsonPath.read(history(actionId), "$[*].content_history_action"))
          .contains("REWORK", "DRAFT_CREATE");
    }

    @Test
    @DisplayName("an approver's fix of a rejected version is approved at once")
    void given_approverFixesRejectedVersion_should_beApproved() throws Exception {
      // Arrange
      String actionId = createAction(author);
      reject(actionId);
      String draftId = createDraft(approver, actionId, "echo fixed");

      // Act
      publish(approver, actionId, draftId, update(actionId, "echo fixed"));

      // Assert
      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("a version fixed by someone else shows who fixed it and when, not its author")
    void given_rejectedVersionFixedByAnother_should_showLastEditor() throws Exception {
      // Arrange
      String actionId = createAction(author);
      reject(actionId);
      String draftId = createDraft(approver, actionId, "echo fixed");

      // Act
      publish(approver, actionId, draftId, update(actionId, "echo fixed"));

      // Assert
      String versionsBody =
          body(mvc.perform(get(url("/" + actionId + "/versions"))).andExpect(status().isOk()));
      assertThat((String) JsonPath.read(versionsBody, "$[0].payload_last_modified_by_name"))
          .contains("Approver");
      Instant createdAt = Instant.parse(JsonPath.read(versionsBody, "$[0].payload_created_at"));
      Instant lastEditedAt =
          Instant.parse(JsonPath.read(versionsBody, "$[0].payload_last_edited_at"));
      assertThat(lastEditedAt).isAfterOrEqualTo(createdAt);
      String detail = detail(actionId);
      assertThat((String) JsonPath.read(detail, "$.action_last_modified_by_name"))
          .contains("Approver");
      assertThat(Instant.parse(JsonPath.read(detail, "$.action_last_edited_at")))
          .isEqualTo(lastEditedAt);
    }

    @Test
    @DisplayName("a rejected version is fixed in one draft at most")
    void given_secondDraftOfRejectedVersion_should_refuse() throws Exception {
      // Arrange
      String actionId = createAction(author);
      reject(actionId);
      createDraft(author, actionId, "echo first fix");

      // Act / Assert
      createDraftAs(author, actionId, "echo second fix").andExpect(status().isBadRequest());
    }
  }

  @Nested
  @DisplayName("Announcing a fixed version that waits for approval")
  class ReworkNotification {

    // The payload version of an action, read in raw JDBC like the rest of this class's raw reads.
    private String payloadIdOf(String actionId) {
      entityManager.flush();
      return entityManager
          .unwrap(Session.class)
          .doReturningWork(
              connection -> {
                try (PreparedStatement statement =
                    connection.prepareStatement(
                        "SELECT injector_contract_payload FROM injectors_contracts"
                            + " WHERE injector_contract_id = ?")) {
                  statement.setString(1, actionId);
                  try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getString(1) : null;
                  }
                }
              });
    }

    // The "waits for approval" announcements of a version, which live triggers turn into alerts.
    private long pendingAnnouncements(String payloadId) {
      return applicationEvents.stream(PayloadApprovalChanged.class)
          .filter(event -> event.payloadId().equals(payloadId) && !event.rejected())
          .count();
    }

    @Test
    @DisplayName(
        "given an author without Approve content sending a fixed rejected version again, should"
            + " announce that it waits for approval")
    void given_authorResubmitsRejectedVersion_should_announcePending() throws Exception {
      // Arrange
      String actionId = createAction(author);
      reject(actionId);
      String payloadId = payloadIdOf(actionId);
      long before = pendingAnnouncements(payloadId);
      String draftId = createDraft(author, actionId, "echo fixed");

      // Act
      publish(author, actionId, draftId, update(actionId, "echo fixed"));

      // Assert
      assertThat(approvalStatus(actionId)).isEqualTo("PENDING");
      assertThat(pendingAnnouncements(payloadId)).isEqualTo(before + 1);
    }

    @Test
    @DisplayName(
        "given an approver fixing a rejected version, should approve it at once and announce"
            + " nothing")
    void given_approverResubmitsRejectedVersion_should_announceNothing() throws Exception {
      // Arrange
      String actionId = createAction(author);
      reject(actionId);
      String payloadId = payloadIdOf(actionId);
      long before = pendingAnnouncements(payloadId);
      String draftId = createDraft(approver, actionId, "echo fixed");

      // Act
      publish(approver, actionId, draftId, update(actionId, "echo fixed"));

      // Assert
      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");
      assertThat(pendingAnnouncements(payloadId)).isEqualTo(before);
    }
  }

  // -- Drafts of new actions, my drafts, rejection reasons, the Draft filter --

  private ThreatArsenalActionCreateInput newActionInput(String name) {
    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    return ThreatArsenalInputFixture.createDefaultCommandLineAction(List.of(domain.getId()), name);
  }

  private PayloadDraftInput newActionContent(String name) {
    return new PayloadDraftInput(mapper.createObjectNode().put("action_name", name));
  }

  private String createNewActionDraft(Authentication as, String name) throws Exception {
    return JsonPath.read(
        body(
            mvc.perform(
                    post(url("/new_action_drafts"))
                        .with(authentication(as))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(asJsonString(newActionContent(name))))
                .andExpect(status().isOk())),
        "$.draft_id");
  }

  private String newActionDrafts(Authentication as) throws Exception {
    return body(
        mvc.perform(get(url("/new_action_drafts")).with(authentication(as)))
            .andExpect(status().isOk()));
  }

  private String publishNewActionDraft(Authentication as, String draftId, String name)
      throws Exception {
    return JsonPath.read(
        body(
            mvc.perform(
                    post(url("/new_action_drafts/" + draftId + "/publish"))
                        .with(authentication(as))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(asJsonString(newActionInput(name))))
                .andExpect(status().isOk())),
        "$.injector_contract_id");
  }

  private SearchPaginationInput approvalFilter(String... values) {
    return filterOn("action_payload_approval_status", values);
  }

  private SearchPaginationInput statusFilter(String... values) {
    return filterOn("action_payload_status", values);
  }

  private SearchPaginationInput filterOn(String key, String... values) {
    Filters.Filter filter = new Filters.Filter();
    filter.setKey(key);
    filter.setOperator(Filters.FilterOperator.eq);
    filter.setMode(Filters.FilterMode.or);
    filter.setValues(List.of(values));
    Filters.FilterGroup group = new Filters.FilterGroup();
    group.setMode(Filters.FilterMode.and);
    group.setFilters(new ArrayList<>(List.of(filter)));
    return PaginationFixture.getDefault().size(1000).filterGroup(group).build();
  }

  private List<String> searchIds(SearchPaginationInput input) throws Exception {
    return JsonPath.read(
        body(
            mvc.perform(
                    post(url("/search"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(asJsonString(input)))
                .andExpect(status().isOk())),
        "$.content[*].injector_contract_id");
  }

  @Nested
  @DisplayName("Showing what a version changes")
  class Changes {

    private List<String> changedFields(String json) {
      return JsonPath.read(json, "$[*].field");
    }

    private String changes(Authentication as, String actionId, String comparedTo) throws Exception {
      return body(
          mvc.perform(
                  get(url("/" + actionId + "/changes"))
                      .param("compared_to", comparedTo)
                      .with(authentication(as)))
              .andExpect(status().isOk()));
    }

    @Test
    @DisplayName("given a version that only renames the action, should show the name change")
    void given_nameOnlyVersion_should_listName() throws Exception {
      // Arrange
      String v1 = createAction(approver);
      String v2 = updateAs(approver, v1, update(v1, "echo baseline"));
      String renamed = "Renamed " + UUID.randomUUID();
      String v3 = updateAs(approver, v2, edit(renamed, null, "echo baseline"));

      // Act
      String json = changes(reader, v3, v2);

      // Assert
      assertThat(changedFields(json)).containsExactly("payload_name");
      assertThat((String) JsonPath.read(json, "$[0].after")).isEqualTo(renamed);
    }

    @Test
    @DisplayName("given a version that only changes the description, should show it")
    void given_descriptionOnlyVersion_should_listDescription() throws Exception {
      // Arrange
      String v1 = createAction(approver);
      String v2 = updateAs(approver, v1, update(v1, "echo baseline"));
      String name = JsonPath.read(detail(v2), "$.action_labels.en");
      String v3 = updateAs(approver, v2, edit(name, "Prints the current user", "echo baseline"));

      // Act
      String json = changes(reader, v3, v2);

      // Assert
      assertThat(changedFields(json)).containsExactly("payload_description");
    }

    @Test
    @DisplayName("given a first version, should show everything it has as added")
    void given_firstVersion_should_listEverythingAdded() throws Exception {
      // Arrange
      String v1 = createAction(approver);

      // Act
      String json =
          body(
              mvc.perform(get(url("/" + v1 + "/changes")).with(authentication(reader)))
                  .andExpect(status().isOk()));

      // Assert
      assertThat(changedFields(json)).contains("payload_name", "command_content");
      assertThat((List<Object>) JsonPath.read(json, "$[?(@.field == 'payload_name')].before"))
          .containsExactly((Object) null);
    }

    @Test
    @DisplayName("given a version of another payload, should refuse the comparison")
    void given_otherPayload_should_beBadRequest() throws Exception {
      // Arrange
      String one = createAction(approver);
      String other = createAction(approver);

      // Act / Assert
      mvc.perform(
              get(url("/" + one + "/changes"))
                  .param("compared_to", other)
                  .with(authentication(reader)))
          .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName(
        "given a draft's content, should show what it changes in its version, without saving")
    void given_draftContent_should_listChangesWithoutSaving() throws Exception {
      // Arrange
      String v1 = createAction(approver);
      String v2 = updateAs(approver, v1, update(v1, "echo baseline"));
      int versionsBefore = versions(v2).size();

      // Act
      String json =
          body(
              mvc.perform(
                      post(url("/" + v2 + "/changes"))
                          .with(authentication(author))
                          .with(csrf())
                          .contentType(MediaType.APPLICATION_JSON)
                          .content(
                              asJsonString(
                                  edit("Draft name " + UUID.randomUUID(), null, "echo baseline"))))
                  .andExpect(status().isOk()));

      // Assert
      assertThat(changedFields(json)).containsExactly("payload_name");
      assertThat(versions(v2)).hasSize(versionsBefore);
      assertThat((String) JsonPath.read(detail(v2), "$.action_labels.en"))
          .isNotEqualTo(JsonPath.read(json, "$[0].after"));
    }

    @Test
    @DisplayName("given a version that only renames the action, its history should list the name")
    void given_nameOnlyVersion_should_listNameInHistory() throws Exception {
      // Arrange
      String v1 = createAction(approver);
      String v2 = updateAs(approver, v1, update(v1, "echo baseline"));
      String v3 =
          updateAs(approver, v2, edit("Renamed " + UUID.randomUUID(), null, "echo baseline"));
      String v3Number = JsonPath.read(detail(v3), "$.action_payload_version");

      // Act
      String history = history(v3);

      // Assert
      List<String> fields =
          JsonPath.read(
              history,
              "$[?(@.content_history_action == 'UPDATE' && @.content_history_version == '"
                  + v3Number
                  + "')].content_history_details.changes[*].field");
      assertThat(fields).containsExactly("payload_name");
    }
  }

  @Nested
  @DisplayName("Saving a new action as a draft")
  class NewAction {

    @Test
    @DisplayName(
        "given an author saving the Create form as a draft, should keep it without any action or"
            + " version, and save it again")
    void given_newActionDraft_should_createNoAction() throws Exception {
      // Arrange
      String name = "New action draft " + UUID.randomUUID();
      List<String> before = searchIds(PaginationFixture.getDefault().size(1000).build());

      // Act
      String draftId = createNewActionDraft(author, name);
      String saved =
          body(
              mvc.perform(
                      put(url("/new_action_drafts/" + draftId))
                          .with(authentication(author))
                          .with(csrf())
                          .contentType(MediaType.APPLICATION_JSON)
                          .content(asJsonString(newActionContent(name + " v2"))))
                  .andExpect(status().isOk()));

      // Assert
      assertThat((String) JsonPath.read(saved, "$.draft_content.action_name"))
          .isEqualTo(name + " v2");
      assertThat((Boolean) JsonPath.read(saved, "$.draft_new_action")).isTrue();
      assertThat((String) JsonPath.read(saved, "$.draft_action_id")).isNull();
      assertThat((List<String>) JsonPath.read(newActionDrafts(approver), "$[*].draft_id"))
          .contains(draftId);
      assertThat(searchIds(PaginationFixture.getDefault().size(1000).build()))
          .containsExactlyInAnyOrderElementsOf(before);
    }

    @Test
    @DisplayName(
        "given an author publishing the draft of a new action, should create v1.0.0 pending and"
            + " drop the draft")
    void given_authorPublishesNewActionDraft_should_createPendingFirstVersion() throws Exception {
      // Arrange
      String name = "Published new action " + UUID.randomUUID();
      String draftId = createNewActionDraft(author, name);

      // Act
      String actionId = publishNewActionDraft(author, draftId, name);

      // Assert
      assertThat(versions(actionId)).containsExactly("1.0.0");
      assertThat(approvalStatus(actionId)).isEqualTo("PENDING");
      assertThat((List<String>) JsonPath.read(newActionDrafts(author), "$[*].draft_id"))
          .doesNotContain(draftId);
    }

    @Test
    @DisplayName("given an approver publishing the draft of a new action, should approve v1.0.0")
    void given_approverPublishesNewActionDraft_should_approveFirstVersion() throws Exception {
      // Arrange
      String name = "Approved new action " + UUID.randomUUID();
      String draftId = createNewActionDraft(approver, name);

      // Act
      String actionId = publishNewActionDraft(approver, draftId, name);

      // Assert
      assertThat(versions(actionId)).containsExactly("1.0.0");
      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName(
        "given a draft of a new action saved by an author, should be listed for a reader, who"
            + " cannot change or discard it")
    void given_newActionDraftOfAnother_should_beListedForReaderWhoCannotChangeIt()
        throws Exception {
      // Arrange
      String name = "Shared new action draft " + UUID.randomUUID();
      String draftId = createNewActionDraft(author, name);

      // Act
      String listed = newActionDrafts(reader);

      // Assert
      assertThat((List<String>) JsonPath.read(listed, "$[*].draft_id")).contains(draftId);
      mvc.perform(
              put(url("/new_action_drafts/" + draftId))
                  .with(authentication(reader))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(newActionContent(name + " changed"))))
          .andExpect(status().isForbidden());
      mvc.perform(
              delete(url("/new_action_drafts/" + draftId))
                  .with(authentication(reader))
                  .with(csrf()))
          .andExpect(status().isForbidden());
      assertThat((List<String>) JsonPath.read(newActionDrafts(author), "$[*].draft_id"))
          .contains(draftId);
    }

    @Test
    @DisplayName(
        "given a draft of a new action saved by an author, should be listed for an approver")
    void given_newActionDraftOfAuthor_should_beListedForApprover() throws Exception {
      // Arrange
      String draftId = createNewActionDraft(author, "Approver sees " + UUID.randomUUID());

      // Act
      String listed = newActionDrafts(approver);

      // Assert
      assertThat((List<String>) JsonPath.read(listed, "$[*].draft_id")).contains(draftId);
    }

    @Test
    @DisplayName("given a discarded new action draft, should be gone")
    void given_discardedNewActionDraft_should_beGone() throws Exception {
      // Arrange
      String draftId = createNewActionDraft(author, "Discarded " + UUID.randomUUID());

      // Act
      mvc.perform(
              delete(url("/new_action_drafts/" + draftId))
                  .with(authentication(author))
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      assertThat((List<String>) JsonPath.read(newActionDrafts(author), "$[*].draft_id"))
          .doesNotContain(draftId);
    }

    @Test
    @DisplayName("given a user who cannot create actions, should be forbidden")
    void given_reader_should_beForbidden() throws Exception {
      // Act / Assert
      mvc.perform(
              post(url("/new_action_drafts"))
                  .with(authentication(reader))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(newActionContent("Forbidden"))))
          .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName(
        "given the draft of an action, should not be found among the drafts of new actions, and"
            + " the other way round")
    void given_draftOfOtherKind_should_beNotFound() throws Exception {
      // Arrange
      String actionId = createAction(approver);
      String actionDraft = createDraft(author, actionId, "echo existing");
      String newActionDraft = createNewActionDraft(author, "Other kind " + UUID.randomUUID());

      // Act / Assert
      mvc.perform(
              put(url("/new_action_drafts/" + actionDraft))
                  .with(authentication(author))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(newActionContent("hijack"))))
          .andExpect(status().isNotFound());
      mvc.perform(
              put(url("/" + actionId + "/drafts/" + newActionDraft))
                  .with(authentication(author))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(draftContent("echo hijack"))))
          .andExpect(status().isNotFound());
    }
  }

  @Nested
  @DisplayName("Showing why a version was rejected")
  class RejectionReason {

    @Test
    @DisplayName(
        "given a rejected version, should carry the rejection reason on the version and on its"
            + " fix draft")
    void given_rejectedVersion_should_carryReason() throws Exception {
      // Arrange
      String actionId = createAction(author);
      reject(actionId);

      // Act
      String draftId = createDraft(author, actionId, "echo fixed");

      // Assert
      String versionsBody =
          body(mvc.perform(get(url("/" + actionId + "/versions"))).andExpect(status().isOk()));
      assertThat((String) JsonPath.read(versionsBody, "$[0].payload_rejection_reason"))
          .isEqualTo("Deletes system logs");
      String list = drafts(actionId);
      assertThat((String) JsonPath.read(list, "$[0].draft_id")).isEqualTo(draftId);
      assertThat((String) JsonPath.read(list, "$[0].draft_rework_reason"))
          .isEqualTo("Deletes system logs");
    }
  }

  @Nested
  @DisplayName("Filtering the actions with a draft")
  class DraftFilter {

    @Test
    @DisplayName(
        "given the Draft value of the Status filter, should list only the actions with a draft,"
            + " or with one of the other ticked statuses")
    void given_draftStatusFilter_should_listActionsWithDraft() throws Exception {
      // Arrange
      String withDraft = createAction(approver);
      createDraft(author, withDraft, "echo draft");
      String withoutDraft = createAction(approver);
      String status = JsonPath.read(detail(withoutDraft), "$.action_status");

      // Act
      List<String> drafts = searchIds(statusFilter("DRAFT"));
      List<String> draftsOrStatus = searchIds(statusFilter(status, "DRAFT"));

      // Assert
      assertThat(drafts).contains(withDraft).doesNotContain(withoutDraft);
      assertThat(draftsOrStatus).contains(withDraft, withoutDraft);
    }

    @Test
    @DisplayName(
        "given a view saved with Draft in the Approval filter, should still list the actions with"
            + " a draft, or with one of the other ticked statuses")
    void given_draftApprovalFilter_should_listActionsWithDraft() throws Exception {
      // Arrange
      String withDraft = createAction(approver);
      createDraft(author, withDraft, "echo draft");
      String approvedOnly = createAction(approver);
      String pending = createAction(author);

      // Act
      List<String> drafts = searchIds(approvalFilter("DRAFT"));
      List<String> draftsOrPending = searchIds(approvalFilter("PENDING", "DRAFT"));

      // Assert
      assertThat(drafts).contains(withDraft).doesNotContain(approvedOnly, pending);
      assertThat(draftsOrPending).contains(withDraft, pending).doesNotContain(approvedOnly);
    }

    @Test
    @DisplayName(
        "given an action with a draft, should count it under the Status facet, not the Approval"
            + " facet")
    void given_actionWithDraft_should_countDraftUnderStatus() throws Exception {
      // Arrange
      String withDraft = createAction(approver);
      createDraft(author, withDraft, "echo draft");

      // Act
      String counts =
          body(
              mvc.perform(
                      post(url("/facet-counts"))
                          .with(csrf())
                          .contentType(MediaType.APPLICATION_JSON)
                          .content(asJsonString(PaginationFixture.getDefault().build())))
                  .andExpect(status().isOk()));

      // Assert
      assertThat(((Number) JsonPath.read(counts, "$.statuses.DRAFT")).longValue())
          .isGreaterThanOrEqualTo(1);
      assertThat((Map<String, Object>) JsonPath.read(counts, "$.approvals"))
          .doesNotContainKey("DRAFT");
    }
  }
}
