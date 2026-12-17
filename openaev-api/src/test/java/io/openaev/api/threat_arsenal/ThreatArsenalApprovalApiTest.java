package io.openaev.api.threat_arsenal;

import static io.openaev.api.threat_arsenal.ThreatArsenalApi.TENANT_THREAT_ARSENAL_URL;
import static io.openaev.rest.payload.PayloadApi.PAYLOAD_URI;
import static io.openaev.service.UserService.buildAuthenticationToken;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionCreateInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalActionUpdateInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalApproveInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalRejectInput;
import io.openaev.api.threat_arsenal.dto.ThreatArsenalReopenInput;
import io.openaev.context.TxCtx;
import io.openaev.database.model.*;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.InjectorContractRepository;
import io.openaev.database.repository.PayloadRepository;
import io.openaev.integration.impl.injectors.openaev.OpenaevInjectorIntegrationFactory;
import io.openaev.migration.V6_20261217100300000__Grant_approve_content_to_threat_arsenal_managers;
import io.openaev.rest.payload.form.PayloadUpsertInput;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.rest.role.form.RoleInput;
import io.openaev.service.account.ReservedServiceAccount;
import io.openaev.service.payload_approval.PayloadApprovalService;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;
import org.flywaydb.core.api.configuration.Configuration;
import org.flywaydb.core.api.migration.Context;
import org.hibernate.Session;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Threat Arsenal payload approval")
class ThreatArsenalApprovalApiTest extends IntegrationTest {

  @Autowired private BuiltinConnectorRegistration builtinConnectorRegistration;
  @Autowired private MockMvc mvc;
  @Autowired private PayloadRepository payloadRepository;
  @Autowired private PayloadService payloadService;
  @Autowired private PayloadApprovalService payloadApprovalService;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private InjectorContractRepository injectorContractRepository;
  @Autowired private ScenarioComposer scenarioComposer;
  @Autowired private DomainComposer domainComposer;
  @Autowired private UserComposer userComposer;
  @Autowired private TenantGroupComposer tenantGroupComposer;
  @Autowired private TenantRoleComposer tenantRoleComposer;
  @Autowired private InjectorContractComposer injectorContractComposer;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private OpenaevInjectorIntegrationFactory openaevInjectorIntegrationFactory;

  @Autowired
  private V6_20261217100300000__Grant_approve_content_to_threat_arsenal_managers
      approveContentUpgrade;

  private Authentication author;
  private Authentication approver;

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
    // Holds Manage too, so it can author the actions whose auto-approval the tests check.
    approver =
        buildAuthenticationToken(
            userWith(
                "Approver",
                Capability.ACCESS_THREAT_ARSENALS,
                Capability.MANAGE_THREAT_ARSENALS,
                Capability.APPROVE_THREAT_ARSENALS));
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

  /** Creates a command action as the given user and returns its action id. */
  private String createAction(Authentication as) throws Exception {
    Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
    ThreatArsenalActionCreateInput input =
        ThreatArsenalInputFixture.createDefaultCommandLineAction(
            List.of(domain.getId()), "Approval action " + UUID.randomUUID());
    String response =
        mvc.perform(
                post(url(""))
                    .with(authentication(as))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(input)))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.injector_contract_id");
  }

  private String detail(String actionId) throws Exception {
    return mvc.perform(get(url("/" + actionId)))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String approvalStatus(String actionId) throws Exception {
    return JsonPath.read(detail(actionId), "$.action_approval_status");
  }

  private String nameOf(String actionId) throws Exception {
    return JsonPath.read(detail(actionId), "$.action_labels.en");
  }

  /** An update of the action keeping its name (names are unique in a tenant). */
  private ThreatArsenalActionUpdateInput update(String actionId, String content, String description)
      throws Exception {
    return new ThreatArsenalActionUpdateInput(
        nameOf(actionId),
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

  /** Saves the action and returns the action of the version the save leaves (new or same). */
  private String updateAs(Authentication as, String actionId, ThreatArsenalActionUpdateInput input)
      throws Exception {
    String response =
        mvc.perform(
                put(url("/" + actionId))
                    .with(authentication(as))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(asJsonString(input)))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(response, "$.injector_contract_id");
  }

  /**
   * An edit of an approved action adds a pending version (its own action); the approved version
   * stays approved and keeps its injects.
   */
  private void assertPendingVersion(String approvedActionId, String newActionId) throws Exception {
    assertThat(newActionId).isNotEqualTo(approvedActionId);
    assertThat(approvalStatus(approvedActionId)).isEqualTo("APPROVED");
    assertThat(approvalStatus(newActionId)).isEqualTo("PENDING");
  }

  private ResultActions approveAs(Authentication as, String actionId) throws Exception {
    return mvc.perform(
        post(url("/" + actionId + "/approve"))
            .with(authentication(as))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(asJsonString(new ThreatArsenalApproveInput(null))));
  }

  @Nested
  @DisplayName("Status computed on write")
  class Writes {

    @Test
    @DisplayName("an author's new action is pending, an approver's is auto-approved and recorded")
    void given_creators_should_computeStatus() throws Exception {
      String byAuthor = createAction(author);
      String byApprover = createAction(approver);

      assertThat(approvalStatus(byAuthor)).isEqualTo("PENDING");
      String approverDetail = detail(byApprover);
      assertThat((String) JsonPath.read(approverDetail, "$.action_approval_status"))
          .isEqualTo("APPROVED");
      assertThat(
              (Boolean)
                  JsonPath.read(approverDetail, "$.action_approval_latest.approval_automatic"))
          .isTrue();
      assertThat(
              (String)
                  JsonPath.read(approverDetail, "$.action_approval_latest.approval_actor_name"))
          .isEqualTo("Approver User");
    }

    @Test
    @DisplayName(
        "an author's content edit of an approved action adds a pending version, the approved one"
            + " stays approved")
    void given_authorEdits_should_addPendingVersion() throws Exception {
      String actionId = createAction(approver);

      String newActionId = updateAs(author, actionId, update(actionId, "echo changed", null));

      assertPendingVersion(actionId, newActionId);
    }

    @Test
    @DisplayName("an approver's content edit adds a version approved at once")
    void given_approverEdits_should_addApprovedVersion() throws Exception {
      String actionId = createAction(approver);

      String newActionId = updateAs(approver, actionId, update(actionId, "echo changed", null));

      assertThat(newActionId).isNotEqualTo(actionId);
      assertThat(approvalStatus(newActionId)).isEqualTo("APPROVED");
    }

    private String collectorUpsert(Authentication as, String externalId) throws Exception {
      Domain domain = domainComposer.forDomain(DomainFixture.getRandomDomain()).persist().get();
      PayloadUpsertInput upsertInput =
          PayloadInputFixture.getDefaultCommandPayloadUpsertInput(Set.of(domain));
      upsertInput.setExternalId(externalId);
      return mvc.perform(
              post(PAYLOAD_URI + "/upsert")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(upsertInput))
                  .with(authentication(as))
                  .with(csrf()))
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    @Test
    @DisplayName(
        "a payload pushed by a collector with the integrations service account is approved"
            + " automatically, the account recorded as approver")
    void given_collectorUpsertAsIntegrationsAccount_should_beAutoApproved() throws Exception {
      User account =
          userWith(
              "Integrations",
              ReservedServiceAccount.CATALOG_CONNECTOR
                  .access()
                  .capabilities()
                  .toArray(Capability[]::new));

      String created =
          collectorUpsert(buildAuthenticationToken(account), "approval-collector-account");

      assertThat((String) JsonPath.read(created, "$.payload_approval_status"))
          .isEqualTo("APPROVED");
      List<PayloadApproval> history =
          payloadApprovalService.history(JsonPath.read(created, "$.payload_id"));
      assertThat(history).hasSize(1);
      assertThat(history.getFirst().isAutomatic()).isTrue();
      assertThat(history.getFirst().getOrigin()).isEqualTo(PayloadApproval.ORIGIN.COLLECTOR);
      assertThat(history.getFirst().getActor().getId()).isEqualTo(account.getId());
    }

    @Test
    @DisplayName("a payload pushed by a collector whose account lacks Approve content is pending")
    void given_collectorUpsertWithoutApproveContent_should_bePending() throws Exception {
      User account =
          userWith(
              "Collector",
              Capability.ACCESS_THREAT_ARSENALS,
              Capability.MANAGE_THREAT_ARSENALS,
              Capability.MANAGE_PAYLOADS);

      String created =
          collectorUpsert(buildAuthenticationToken(account), "approval-collector-payload");

      assertThat((String) JsonPath.read(created, "$.payload_approval_status")).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("the same collector payload pushed again creates no version")
    void given_identicalCollectorResync_should_createNoVersion() throws Exception {
      Authentication account =
          buildAuthenticationToken(
              userWith(
                  "Integrations",
                  ReservedServiceAccount.CATALOG_CONNECTOR
                      .access()
                      .capabilities()
                      .toArray(Capability[]::new)));

      String first = collectorUpsert(account, "approval-collector-resync");
      String second = collectorUpsert(account, "approval-collector-resync");

      assertThat((String) JsonPath.read(second, "$.payload_id"))
          .isEqualTo(JsonPath.read(first, "$.payload_id"));
      assertThat((String) JsonPath.read(second, "$.payload_approval_status")).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("a duplicate by an approver is auto-approved, by an author pending")
    void given_duplicates_should_followTheActor() throws Exception {
      String origin = createAction(approver);

      String byAuthor =
          mvc.perform(
                  post(url("/" + origin + "/duplicate")).with(authentication(author)).with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();
      String byApprover =
          mvc.perform(
                  post(url("/" + origin + "/duplicate"))
                      .with(authentication(approver))
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThat(approvalStatus(JsonPath.read(byAuthor, "$.injector_contract_id")))
          .isEqualTo("PENDING");
      assertThat(approvalStatus(JsonPath.read(byApprover, "$.injector_contract_id")))
          .isEqualTo("APPROVED");
    }
  }

  @Nested
  @DisplayName("Approve and reject")
  class Decisions {

    @Test
    @DisplayName("an approver approves a pending version")
    void given_approver_should_approve() throws Exception {
      String actionId = createAction(author);

      String response =
          mvc.perform(
                  post(url("/" + actionId + "/approve"))
                      .with(authentication(approver))
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(new ThreatArsenalApproveInput("OK"))))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThat((String) JsonPath.read(response, "$.action_approval_status"))
          .isEqualTo("APPROVED");
      assertThat((String) JsonPath.read(response, "$.action_approval_latest.approval_origin"))
          .isEqualTo("APPROVE");
      assertThat((String) JsonPath.read(response, "$.action_approval_latest.approval_comment"))
          .isEqualTo("OK");
    }

    @Test
    @DisplayName("an author cannot approve, even their own action")
    void given_author_should_beForbidden() throws Exception {
      String actionId = createAction(author);

      approveAs(author, actionId).andExpect(status().isForbidden());
      assertThat(approvalStatus(actionId)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName(
        "a pending version replaced by a newer one is superseded: it can no longer be approved, nor"
            + " an approved version")
    void given_supersededOrApprovedVersion_should_refuse() throws Exception {
      String first = createAction(author);
      String second = updateAs(author, first, update(first, "echo swapped", null));

      assertThat(approvalStatus(first)).isEqualTo("SUPERSEDED");
      assertThat(approvalStatus(second)).isEqualTo("PENDING");
      approveAs(approver, first).andExpect(status().isBadRequest());

      String approved = createAction(approver);
      approveAs(approver, approved).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("rejecting needs a reason; the history keeps every step, newest first")
    void given_reject_should_requireReasonAndRecordHistory() throws Exception {
      String actionId = createAction(author);

      mvc.perform(
              post(url("/" + actionId + "/reject"))
                  .with(authentication(approver))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(new ThreatArsenalRejectInput(""))))
          .andExpect(status().isBadRequest());

      mvc.perform(
              post(url("/" + actionId + "/reject"))
                  .with(authentication(approver))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(new ThreatArsenalRejectInput("Deletes system logs"))))
          .andExpect(status().isOk());
      assertThat(approvalStatus(actionId)).isEqualTo("REJECTED");

      // The author fixes it: a new version waits for approval, the rejected one stays rejected.
      String fixed = updateAs(author, actionId, update(actionId, "echo fixed", null));
      assertThat(approvalStatus(fixed)).isEqualTo("PENDING");
      assertThat(approvalStatus(actionId)).isEqualTo("REJECTED");

      String history =
          mvc.perform(get(url("/" + actionId + "/approvals")))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      List<String> origins = JsonPath.read(history, "$[*].approval_origin");
      assertThat(origins).containsExactly("REJECT", "CREATE");
      assertThat((String) JsonPath.read(history, "$[0].approval_comment"))
          .isEqualTo("Deletes system logs");
    }

    @Test
    @DisplayName("a payload-less built-in action cannot be approved: it needs no approval")
    void given_payloadLessAction_should_refuse() throws Exception {
      InjectorContract contract =
          injectorContractComposer
              .forInjectorContract(InjectorContractFixture.createDefaultInjectorContract())
              .withInjector(injectorFixture.getWellKnownOaevImplantInjector())
              .persist()
              .get();

      mvc.perform(
              post(url("/" + contract.getId() + "/approve"))
                  .with(authentication(approver))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(new ThreatArsenalApproveInput(null))))
          .andExpect(status().isBadRequest());
    }
  }

  @Nested
  @DisplayName("Taking a decision back")
  class TakingBack {

    private ResultActions rejectAs(Authentication as, String actionId, String reason)
        throws Exception {
      return mvc.perform(
          post(url("/" + actionId + "/reject"))
              .with(authentication(as))
              .with(csrf())
              .contentType(MediaType.APPLICATION_JSON)
              .content(asJsonString(new ThreatArsenalRejectInput(reason))));
    }

    private ResultActions reopenAs(Authentication as, String actionId, String note)
        throws Exception {
      return mvc.perform(
          post(url("/" + actionId + "/reopen"))
              .with(authentication(as))
              .with(csrf())
              .contentType(MediaType.APPLICATION_JSON)
              .content(asJsonString(new ThreatArsenalReopenInput(note))));
    }

    private String latestApprovedPayloadId(String actionId) {
      entityManager.flush();
      entityManager.clear();
      InjectorContract contract = injectorContractRepository.findById(actionId).orElseThrow();
      // The newest approved version of the action's payload.
      return payloadRepository
          .findAllVersionsByTenantIdAndPayloadId(
              Tenant.DEFAULT_TENANT_UUID, contract.getPayload().getId())
          .stream()
          .filter(v -> v.getApprovalStatus() == Payload.PAYLOAD_APPROVAL_STATUS.APPROVED)
          .max(java.util.Comparator.comparing(Payload::getCreatedAt))
          .map(Payload::getId)
          .orElse(null);
    }

    private String payloadIdOf(String actionId) {
      return injectorContractRepository.findById(actionId).orElseThrow().getPayload().getId();
    }

    @Test
    @DisplayName("an approver rejects an approved version with a reason, recorded in its history")
    void given_approvedVersion_should_beRejectedByApprover() throws Exception {
      String actionId = createAction(approver);

      rejectAs(approver, actionId, "").andExpect(status().isBadRequest());
      String response =
          rejectAs(approver, actionId, "Approved by mistake")
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThat((String) JsonPath.read(response, "$.action_approval_status"))
          .isEqualTo("REJECTED");
      assertThat((String) JsonPath.read(response, "$.action_approval_latest.approval_comment"))
          .isEqualTo("Approved by mistake");
      assertThat(approvalStatus(actionId)).isEqualTo("REJECTED");
    }

    @Test
    @DisplayName(
        "an approver moves an approved version back to pending, then it can be approved again")
    void given_approvedVersion_should_moveBackToPendingThenApprove() throws Exception {
      String actionId = createAction(approver);

      String response =
          reopenAs(approver, actionId, "Second review")
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertThat((String) JsonPath.read(response, "$.action_approval_status")).isEqualTo("PENDING");
      assertThat((String) JsonPath.read(response, "$.action_approval_latest.approval_origin"))
          .isEqualTo("REOPEN");
      approveAs(approver, actionId).andExpect(status().isOk());
      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("a rejected version can be moved back to pending; a pending one cannot")
    void given_rejectedVersion_should_moveBackToPending() throws Exception {
      String actionId = createAction(author);

      reopenAs(approver, actionId, null).andExpect(status().isBadRequest());
      rejectAs(approver, actionId, "Unsafe").andExpect(status().isOk());
      rejectAs(approver, actionId, "Again").andExpect(status().isBadRequest());
      reopenAs(approver, actionId, null).andExpect(status().isOk());

      assertThat(approvalStatus(actionId)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName(
        "an author cannot reject an approved version nor move it back to pending: it stays"
            + " approved")
    void given_author_should_notTakeBackDecisions() throws Exception {
      String actionId = createAction(approver);

      rejectAs(author, actionId, "Not mine to decide").andExpect(status().isForbidden());
      reopenAs(author, actionId, null).andExpect(status().isForbidden());

      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName(
        "taking back the latest approved version makes the previous approved version the one"
            + " offered")
    void given_latestApprovedTakenBack_should_fallBackToPreviousApproved() throws Exception {
      String first = createAction(approver);
      String second = updateAs(approver, first, update(first, "echo second", null));
      assertThat(latestApprovedPayloadId(first)).isEqualTo(payloadIdOf(second));

      reopenAs(approver, second, null).andExpect(status().isOk());
      assertThat(latestApprovedPayloadId(first)).isEqualTo(payloadIdOf(first));

      approveAs(approver, second).andExpect(status().isOk());
      assertThat(latestApprovedPayloadId(first)).isEqualTo(payloadIdOf(second));

      rejectAs(approver, second, "Breaks the target").andExpect(status().isOk());
      assertThat(latestApprovedPayloadId(first)).isEqualTo(payloadIdOf(first));
    }
  }

  @Nested
  @DisplayName("List column, filter and facet")
  class ListAndFilter {

    @Test
    @DisplayName("the list carries the status, the approval filter and facet counts work")
    void given_approvalFilter_should_returnMatchingActions() throws Exception {
      String pending = createAction(author);
      String approved = createAction(approver);

      Filters.Filter filter = new Filters.Filter();
      filter.setKey("action_payload_approval_status");
      filter.setOperator(Filters.FilterOperator.eq);
      filter.setMode(Filters.FilterMode.or);
      filter.setValues(List.of("PENDING"));
      Filters.FilterGroup filterGroup = new Filters.FilterGroup();
      filterGroup.setMode(Filters.FilterMode.and);
      filterGroup.setFilters(new ArrayList<>(List.of(filter)));
      SearchPaginationInput input =
          PaginationFixture.getDefault().size(1000).filterGroup(filterGroup).build();
      String page =
          mvc.perform(
                  post(url("/search"))
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input)))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      List<String> ids = JsonPath.read(page, "$.content[*].injector_contract_id");
      List<String> statuses =
          JsonPath.read(page, "$.content[*].action_payload.payload_approval_status");
      assertThat(ids).contains(pending).doesNotContain(approved);
      assertThat(statuses).containsOnly("PENDING");

      String counts =
          mvc.perform(
                  post(url("/facet-counts"))
                      .with(csrf())
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(PaginationFixture.getDefault().build())))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(((Number) JsonPath.read(counts, "$.approvals.PENDING")).longValue())
          .isGreaterThanOrEqualTo(1);
      assertThat(((Number) JsonPath.read(counts, "$.approvals.APPROVED")).longValue())
          .isGreaterThanOrEqualTo(1);
    }
  }

  @Nested
  @DisplayName("Upgrade: existing authors approve, maker-checker is opt-in (Task 3)")
  class UpgradeOptIn {

    private void runUpgrade() {
      entityManager.flush();
      entityManager
          .unwrap(Session.class)
          .doWork(
              connection -> {
                try {
                  approveContentUpgrade.migrate(
                      new Context() {
                        @Override
                        public Configuration getConfiguration() {
                          return null;
                        }

                        @Override
                        public java.sql.Connection getConnection() {
                          return connection;
                        }
                      });
                } catch (Exception e) {
                  throw new RuntimeException(e);
                }
              });
      entityManager.clear();
    }

    @Test
    @DisplayName(
        "an upgraded author is auto-approved; once approve content is removed from their role,"
            + " their content edit waits as a pending version")
    void given_upgradedAuthorThenCapabilityRemoved_should_requireApproval() throws Exception {
      // -- ARRANGE --
      TenantRoleComposer.Composer authorsRoleComposer =
          tenantRoleComposer.forRole(
              TenantRoleFixture.getRole(
                  new HashSet<>(
                      Set.of(
                          Capability.ACCESS_THREAT_ARSENALS, Capability.MANAGE_THREAT_ARSENALS))));
      User upgradedAuthor =
          userComposer
              .forUser(
                  UserFixture.getUser(
                      "Upgraded", "Author", UUID.randomUUID() + "@unittests.invalid"))
              .withGroup(
                  tenantGroupComposer
                      .forGroup(TenantGroupFixture.getGroup())
                      .withRole(authorsRoleComposer))
              .persist()
              .get();
      Role authorsRole = authorsRoleComposer.get();
      tenantRepository.addUserToTenant(upgradedAuthor.getId(), Tenant.DEFAULT_TENANT_UUID);
      tenantMembershipCacheManager.evict(upgradedAuthor.getId(), Tenant.DEFAULT_TENANT_UUID);

      // -- ACT: upgrade --
      runUpgrade();
      Authentication asAuthor = buildAuthenticationToken(upgradedAuthor);
      String actionId = createAction(asAuthor);

      // -- ASSERT: nothing changes for an existing author --
      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");

      // -- ACT: an admin turns maker-checker on for this role --
      mvc.perform(
              put(tenantUri("/api/tenants/{tenantId}/roles/") + authorsRole.getId())
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      asJsonString(
                          new RoleInput(
                              authorsRole.getName(),
                              null,
                              Set.of(
                                  Capability.ACCESS_THREAT_ARSENALS,
                                  Capability.MANAGE_THREAT_ARSENALS)))))
          .andExpect(status().is2xxSuccessful());
      String newActionId =
          updateAs(
              asAuthor, actionId, update(actionId, "echo maker-checker", "Command line payload"));

      // -- ASSERT --
      assertPendingVersion(actionId, newActionId);
    }
  }

  @Nested
  @DisplayName("System-generated payloads are approved (Task 4, US4.1)")
  class SystemGeneratedPayloads {

    private final TxCtx defaultTenant = TxCtx.forTenant(Tenant.DEFAULT_TENANT_UUID);

    private String newDocument() {
      return documentRepository.save(DocumentFixture.getDocumentJpeg()).getId();
    }

    private Set<String> entryIds(Payload payload) {
      return payloadApprovalService.history(payload.getId()).stream()
          .map(PayloadApproval::getId)
          .collect(Collectors.toSet());
    }

    private PayloadApproval latestEntry(Payload payload) {
      return payloadApprovalService.latest(payload.getId()).orElseThrow();
    }

    /** A file drop created the way it was before Task 4: pending, never written by a human. */
    private FileDrop legacyPendingFileDrop(String documentId) {
      // Created in its own tenant-scoped transaction: set the legacy state on the persisted row
      String id = payloadService.createFileDropPayload(defaultTenant, documentId).getId();
      FileDrop fileDrop = (FileDrop) payloadRepository.findById(id).orElseThrow();
      fileDrop.setApprovalStatus(Payload.PAYLOAD_APPROVAL_STATUS.PENDING);
      payloadRepository.save(fileDrop);
      entityManager.flush();
      assertThat(fileDrop.getApprovalStatus()).isEqualTo(Payload.PAYLOAD_APPROVAL_STATUS.PENDING);
      return fileDrop;
    }

    @Test
    @DisplayName("a security-coverage file drop is approved, recorded as a system approval")
    void given_securityCoverageFileDrop_should_beApprovedAsSystem() {
      // -- ACT --
      FileDrop fileDrop = payloadService.createFileDropPayload(defaultTenant, newDocument());

      // -- ASSERT --
      assertThat(fileDrop.getApprovalStatus()).isEqualTo(Payload.PAYLOAD_APPROVAL_STATUS.APPROVED);
      PayloadApproval entry = latestEntry(fileDrop);
      assertThat(entry.getOrigin()).isEqualTo(PayloadApproval.ORIGIN.SYSTEM);
      assertThat(entry.isAutomatic()).isTrue();
      assertThat(entry.getActor()).isNull();
    }

    @Test
    @DisplayName(
        "a pending file drop never written by a human is approved when the coverage reuses it")
    void given_legacyPendingFileDrop_should_beApprovedOnReuse() {
      // -- ARRANGE --
      String documentId = newDocument();
      FileDrop legacy = legacyPendingFileDrop(documentId);
      Scenario scenario =
          scenarioComposer.forScenario(ScenarioFixture.getScenario()).persist().get();
      Set<String> entriesBefore = entryIds(legacy);

      // -- ACT --
      FileDrop reused =
          payloadService.getFileDropPayloadByDocument(defaultTenant, documentId, scenario);

      // -- ASSERT --
      assertThat(reused.getId()).isEqualTo(legacy.getId());
      assertThat(reused.getApprovalStatus()).isEqualTo(Payload.PAYLOAD_APPROVAL_STATUS.APPROVED);
      // Entries written in the same instant cannot be ordered by time: compare by id instead
      List<PayloadApproval> added =
          payloadApprovalService.history(reused.getId()).stream()
              .filter(entry -> !entriesBefore.contains(entry.getId()))
              .toList();
      assertThat(added).hasSize(1);
      assertThat(added.getFirst().getOrigin()).isEqualTo(PayloadApproval.ORIGIN.SYSTEM);
      assertThat(added.getFirst().isAutomatic()).isTrue();
    }

    @Test
    @DisplayName("a pending file drop a human wrote stays pending when the coverage reuses it")
    void given_humanWrittenPendingFileDrop_should_stayPendingOnReuse() {
      // -- ARRANGE --
      String documentId = newDocument();
      FileDrop edited = legacyPendingFileDrop(documentId);
      edited.setLastModifiedBy(testUserHolder.get());
      payloadRepository.save(edited);
      Scenario scenario =
          scenarioComposer.forScenario(ScenarioFixture.getScenario()).persist().get();

      // -- ACT --
      FileDrop reused =
          payloadService.getFileDropPayloadByDocument(defaultTenant, documentId, scenario);

      // -- ASSERT --
      assertThat(reused.getApprovalStatus()).isEqualTo(Payload.PAYLOAD_APPROVAL_STATUS.PENDING);
    }

    @Test
    @DisplayName(
        "an author without approve content changing the dropped file creates a pending version")
    void given_authorEditsFileDropContent_should_createPendingVersion() throws Exception {
      // -- ARRANGE --
      FileDrop fileDrop = payloadService.createFileDropPayload(defaultTenant, newDocument());
      String actionId =
          injectorContractRepository.findInjectorContractByPayload(fileDrop).orElseThrow().getId();
      entityManager.flush();
      ThreatArsenalActionUpdateInput input =
          new ThreatArsenalActionUpdateInput(
              fileDrop.getName(),
              new Endpoint.PLATFORM_TYPE[] {Endpoint.PLATFORM_TYPE.Linux},
              fileDrop.getDescription(),
              null,
              null,
              Payload.PAYLOAD_EXECUTION_ARCH.ALL_ARCHITECTURES,
              new BaseInjectExpectation.EXPECTATION_TYPE[] {},
              Collections.emptyMap(),
              null,
              newDocument(),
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

      // -- ACT --
      String newActionId = updateAs(author, actionId, input);

      // -- ASSERT --
      assertPendingVersion(actionId, newActionId);
    }
  }

  @Nested
  @DisplayName("Approval rights removed during a session (#8410)")
  class ApprovalRightsRemoved {

    @Test
    @DisplayName(
        "once approve content is removed from their role, a user's edit waits as a pending version"
            + " and they can neither approve nor reject it")
    void given_approveContentRemovedMidSession_should_refuseDecisions() throws Exception {
      // -- ARRANGE --
      TenantRoleComposer.Composer roleComposer =
          tenantRoleComposer.forRole(
              TenantRoleFixture.getRole(
                  new HashSet<>(
                      Set.of(
                          Capability.ACCESS_THREAT_ARSENALS,
                          Capability.MANAGE_THREAT_ARSENALS,
                          Capability.APPROVE_THREAT_ARSENALS))));
      User formerApprover =
          userComposer
              .forUser(
                  UserFixture.getUser(
                      "Former", "Approver", UUID.randomUUID() + "@unittests.invalid"))
              .withGroup(
                  tenantGroupComposer
                      .forGroup(TenantGroupFixture.getGroup())
                      .withRole(roleComposer))
              .persist()
              .get();
      tenantRepository.addUserToTenant(formerApprover.getId(), Tenant.DEFAULT_TENANT_UUID);
      tenantMembershipCacheManager.evict(formerApprover.getId(), Tenant.DEFAULT_TENANT_UUID);
      Role role = roleComposer.get();
      // One authentication reused for every request, like an active browser session
      Authentication session = buildAuthenticationToken(formerApprover);
      String actionId = createAction(session);
      assertThat(approvalStatus(actionId)).isEqualTo("APPROVED");

      // -- ACT: an admin removes Approve content from the role, then the user edits --
      mvc.perform(
              put(tenantUri("/api/tenants/{tenantId}/roles/") + role.getId())
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      asJsonString(
                          new RoleInput(
                              role.getName(),
                              null,
                              Set.of(
                                  Capability.ACCESS_THREAT_ARSENALS,
                                  Capability.MANAGE_THREAT_ARSENALS)))))
          .andExpect(status().is2xxSuccessful());
      String newActionId =
          updateAs(
              session, actionId, update(actionId, "echo after removal", "Command line payload"));

      // -- ASSERT --
      assertPendingVersion(actionId, newActionId);
      approveAs(session, newActionId).andExpect(status().isForbidden());
      mvc.perform(
              post(url("/" + newActionId + "/reject"))
                  .with(authentication(session))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(new ThreatArsenalRejectInput("Not mine to reject"))))
          .andExpect(status().isForbidden());
      assertPendingVersion(actionId, newActionId);
    }
  }

  @Nested
  @DisplayName("Decisions in the History tab")
  class DecisionsInHistory {

    private String history(String actionId) throws Exception {
      return mvc.perform(get(url("/" + actionId + "/history")))
          .andExpect(status().isOk())
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    private void decide(String actionId, String decision, Object input) throws Exception {
      mvc.perform(
              post(url("/" + actionId + "/" + decision))
                  .with(authentication(approver))
                  .with(csrf())
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input)))
          .andExpect(status().isOk());
    }

    private List<Map<String, Object>> rows(String history, String action) {
      return JsonPath.read(history, "$[?(@.content_history_action == '" + action + "')]");
    }

    @Test
    @DisplayName("an explicit approval shows its approver, its comment and the version")
    void given_approvedVersion_should_showApprover() throws Exception {
      // Arrange
      String actionId = createAction(author);

      // Act
      decide(actionId, "approve", new ThreatArsenalApproveInput("Reviewed"));

      // Assert
      List<Map<String, Object>> approvals = rows(history(actionId), "APPROVE");
      assertThat(approvals).hasSize(1);
      assertThat((String) approvals.getFirst().get("content_history_user")).contains("Approver");
      assertThat(approvals.getFirst().get("content_history_automatic")).isEqualTo(false);
      assertThat(approvals.getFirst().get("content_history_version")).isEqualTo("1.0.0");
      assertThat(approvals.getFirst().get("content_history_details"))
          .isEqualTo(Map.of("comment", "Reviewed"));
    }

    @Test
    @DisplayName("a rejection shows its approver and its reason")
    void given_rejectedVersion_should_showApproverAndReason() throws Exception {
      // Arrange
      String actionId = createAction(author);

      // Act
      decide(actionId, "reject", new ThreatArsenalRejectInput("Deletes system logs"));

      // Assert
      List<Map<String, Object>> rejections = rows(history(actionId), "REJECT");
      assertThat(rejections).hasSize(1);
      assertThat((String) rejections.getFirst().get("content_history_user")).contains("Approver");
      assertThat(rejections.getFirst().get("content_history_details"))
          .isEqualTo(Map.of("reason", "Deletes system logs"));
    }

    @Test
    @DisplayName("a version moved back to pending shows who moved it and the comment")
    void given_reopenedVersion_should_showApprover() throws Exception {
      // Arrange
      String actionId = createAction(approver);

      // Act
      decide(actionId, "reopen", new ThreatArsenalReopenInput("Second review"));

      // Assert
      List<Map<String, Object>> reopened = rows(history(actionId), "REOPEN");
      assertThat(reopened).hasSize(1);
      assertThat((String) reopened.getFirst().get("content_history_user")).contains("Approver");
      assertThat(reopened.getFirst().get("content_history_details"))
          .isEqualTo(Map.of("comment", "Second review"));
    }

    @Test
    @DisplayName("an automatic approval names its author")
    void given_approverWrite_should_showAutoApprovalByAuthor() throws Exception {
      // Act
      String actionId = createAction(approver);

      // Assert
      List<Map<String, Object>> approvals = rows(history(actionId), "APPROVE");
      assertThat(approvals).hasSize(1);
      assertThat(approvals.getFirst().get("content_history_automatic")).isEqualTo(true);
      assertThat((String) approvals.getFirst().get("content_history_user")).contains("Approver");
    }

    @Test
    @DisplayName("a pending version replaced before a decision shows as superseded")
    void given_newerPendingVersion_should_showSuperseded() throws Exception {
      // Arrange
      String actionId = createAction(author);

      // Act
      String newer = updateAs(author, actionId, update(actionId, "echo newer", "newer"));

      // Assert
      List<Map<String, Object>> superseded = rows(history(newer), "SUPERSEDE");
      assertThat(superseded).hasSize(1);
      assertThat(superseded.getFirst().get("content_history_version")).isEqualTo("1.0.0");
    }

    @Test
    @DisplayName("a version waiting for approval adds no decision")
    void given_pendingVersion_should_addNoDecision() throws Exception {
      // Act
      String actionId = createAction(author);

      // Assert
      String history = history(actionId);
      assertThat(rows(history, "APPROVE")).isEmpty();
      assertThat(rows(history, "REJECT")).isEmpty();
      assertThat(rows(history, "REOPEN")).isEmpty();
    }
  }
}
