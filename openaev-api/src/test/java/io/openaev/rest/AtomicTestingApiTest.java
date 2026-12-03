package io.openaev.rest;

import static io.openaev.injectors.challenge.ChallengeContract.CHALLENGE_PUBLISH;
import static io.openaev.rest.atomic_testing.AtomicTestingApi.ATOMIC_TESTING_URI;
import static io.openaev.rest.atomic_testing.AtomicTestingApi.TENANT_ATOMIC_TESTING_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.architecture.CoversTenantIsolation;
import io.openaev.database.model.*;
import io.openaev.database.repository.AssetAgentJobRepository;
import io.openaev.database.repository.CredentialSecretReferenceRepository;
import io.openaev.database.repository.DocumentRepository;
import io.openaev.database.repository.FindingOccurrenceRepository;
import io.openaev.database.repository.FindingRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectStatusRepository;
import io.openaev.rest.atomic_testing.form.AtomicTestingInput;
import io.openaev.rest.atomic_testing.form.InjectRecurrenceInput;
import io.openaev.service.finding.FindingOccurrenceService;
import io.openaev.service.period.RecurrenceService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.*;
import io.openaev.utils.fixtures.composers.*;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.annotation.Nullable;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.javacrumbs.jsonunit.core.Option;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Atomic testing API flows. The {@code TenantIsolation} group is the isolation test of {@code
 * injects}: it seeds atomic testings in two tenants and asserts that a caller scoped to one tenant
 * neither reads, finds in a search, nor deletes the other tenant's atomic testing. An atomic
 * testing has no parent simulation or scenario, so the search refusal rests on the statement
 * inspector over {@code injects} alone.
 */
@CoversTenantIsolation("injects")
@TestInstance(PER_CLASS)
@Transactional
public class AtomicTestingApiTest extends IntegrationTest {

  static Inject INJECT_WITH_STATUS_AND_COMMAND_LINES;
  static Inject INJECT_WITHOUT_STATUS;
  static InjectStatus INJECT_STATUS;
  static InjectorContract INJECTOR_CONTRACT;
  static Document DOCUMENT;

  @Autowired private AgentComposer agentComposer;
  @Autowired private EndpointComposer endpointComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private InjectStatusComposer injectStatusComposer;
  @Autowired private InjectExpectationComposer injectExpectationComposer;
  @Autowired private ExecutorFixture executorFixture;
  @Autowired private FindingComposer findingComposer;
  @Autowired private FindingRepository findingRepository;
  @Autowired private FindingOccurrenceRepository findingOccurrenceRepository;
  @Autowired private AssetAgentJobRepository assetAgentJobRepository;
  @Autowired private FindingOccurrenceService findingOccurrenceService;

  @Autowired private MockMvc mvc;
  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectStatusRepository injectStatusRepository;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private EntityManager entityManager;
  @Autowired private ObjectMapper mapper;
  @Autowired private InjectorContractFixture injectorContractFixture;

  @BeforeEach
  void before() {
    INJECTOR_CONTRACT = injectorContractFixture.getWellKnownSingleEmailContract();
    Inject injectWithoutPayload = InjectFixture.getInjectForEmailContract(INJECTOR_CONTRACT);
    INJECT_WITHOUT_STATUS = injectRepository.save(injectWithoutPayload);

    Inject injectWithPayload = InjectFixture.getInjectForEmailContract(INJECTOR_CONTRACT);
    INJECT_WITH_STATUS_AND_COMMAND_LINES = injectRepository.save(injectWithPayload);
    InjectStatus injectStatus = InjectStatusFixture.createPendingInjectStatus();
    injectStatus.setInject(injectWithPayload);
    INJECT_STATUS = injectStatusRepository.save(injectStatus);

    DOCUMENT = documentRepository.save(DocumentFixture.getDocumentJpeg());

    entityManager.flush();
    entityManager.clear();
  }

  private InjectComposer.Composer getAtomicTestingWrapper(
      @Nullable InjectStatus injectStatus, @Nullable Executor executor) {
    InjectStatus injectStatusToSet =
        (injectStatus == null) ? InjectStatusFixture.createDraftInjectStatus() : injectStatus;
    Executor executorToRun = (executor == null) ? executorFixture.getDefaultExecutor() : executor;
    return injectComposer
        .forInject(InjectFixture.getDefaultInject())
        .withEndpoint(
            endpointComposer
                .forEndpoint(EndpointFixture.createEndpoint())
                .withAgent(
                    agentComposer.forAgent(AgentFixture.createDefaultAgentSession(executorToRun))))
        .withInjectStatus(injectStatusComposer.forInjectStatus(injectStatusToSet));
  }

  @Test
  @DisplayName("Find an atomic testing without status")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void findAnAtomicTestingWithoutStatus() throws Exception {
    String response =
        mvc.perform(
                get(ATOMIC_TESTING_URI + "/" + INJECT_WITHOUT_STATUS.getId())
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    // -- ASSERT --
    assertNotNull(response);
    assertEquals(INJECT_WITHOUT_STATUS.getId(), JsonPath.read(response, "$.inject_id"));
  }

  @Test
  @DisplayName(
      "Find an atomic testing with status, command lines and expectation Results from inject content")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void findAnAtomicTestingWithStatusAndCommandLines() throws Exception {
    String url = ATOMIC_TESTING_URI + "/" + INJECT_WITH_STATUS_AND_COMMAND_LINES.getId();
    String expectedInjectId = INJECT_WITH_STATUS_AND_COMMAND_LINES.getId();
    String expectedExpectationsJson =
        """
        [
          {
            "type": "HUMAN_RESPONSE",
            "avgResult": "UNKNOWN",
            "distribution": []
          }
        ]
        """;

    String response =
        mvc.perform(get(url).accept(MediaType.APPLICATION_JSON).with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertNotNull(response, "Response should not be null");

    String actualInjectId = JsonPath.read(response, "$.inject_id");
    assertEquals(expectedInjectId, actualInjectId);

    Object actualExpectations = JsonPath.read(response, "$.inject_expectation_results");
    String actualExpectationsJson = mapper.writeValueAsString(actualExpectations);

    // Match Expectation results
    assertEquals(
        mapper.readTree(expectedExpectationsJson), mapper.readTree(actualExpectationsJson));
  }

  @Test
  @DisplayName("Create and upadte an atomic testing")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void createAndUpdateAnAtomicTesting() throws Exception {
    String response =
        mvc.perform(
                post(ATOMIC_TESTING_URI)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .content(
                        asJsonString(InjectFixture.createAtomicTesting("test", DOCUMENT.getId())))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertNotNull(response);
    String newInjectId = JsonPath.read(response, "$.inject_id");
    response =
        mvc.perform(
                get(ATOMIC_TESTING_URI + "/" + newInjectId)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals(newInjectId, JsonPath.read(response, "$.inject_id"));
    assertEquals("test", JsonPath.read(response, "$.inject_title"));
    List<String> documentIds = JsonPath.read(response, "$.injects_documents");
    assertEquals(1, documentIds.size());

    response =
        mvc.perform(
                put(ATOMIC_TESTING_URI + "/" + newInjectId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .content(asJsonString(InjectFixture.createAtomicTesting("test2", null)))
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertNotNull(response);
    response =
        mvc.perform(
                get(ATOMIC_TESTING_URI + "/" + newInjectId)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals(newInjectId, JsonPath.read(response, "$.inject_id"));
    assertEquals("test2", JsonPath.read(response, "$.inject_title"));
    documentIds = JsonPath.read(response, "$.injects_documents");
    assertEquals(0, documentIds.size());
  }

  @Test
  @DisplayName("Should refuse an atomic testing on a contract made for simulations only")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void given_simulationOnlyContract_should_refuseTheAtomicTesting() throws Exception {
    // -- ARRANGE --
    AtomicTestingInput input = InjectFixture.createAtomicTesting("challenge", null);
    input.setInjectorContract(CHALLENGE_PUBLISH);

    // -- ACT & ASSERT --
    mvc.perform(
            post(ATOMIC_TESTING_URI)
                .contentType(MediaType.APPLICATION_JSON)
                .content(asJsonString(input))
                .with(csrf()))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("Duplicate and delete an atomic testing")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void duplicateAndDeleteAtomicTesting() throws Exception {
    // Duplicate
    String response =
        mvc.perform(
                post(ATOMIC_TESTING_URI + "/" + INJECT_WITHOUT_STATUS.getId() + "/duplicate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertNotNull(response);
    // Assert duplicate
    String newInjectId = JsonPath.read(response, "$.inject_id");
    response =
        mvc.perform(
                get(ATOMIC_TESTING_URI + "/" + newInjectId)
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals(newInjectId, JsonPath.read(response, "$.inject_id"));
    // Delete
    mvc.perform(
            delete(ATOMIC_TESTING_URI + "/" + newInjectId)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful());
    // Assert delete
    mvc.perform(
            get(ATOMIC_TESTING_URI + "/" + newInjectId)
                .accept(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is4xxClientError());
  }

  @Test
  @DisplayName("Launch an Atomic Testing")
  @WithMockUser(
      isAdmin = true,
      autoJoinDefaultTenant = true,
      userFirstName = "Ash",
      userLastName = "Ketchum",
      userMail = "ash.ketchum@unittests.invalid")
  void launchAtomicTesting() throws Exception {
    Inject atomicTesting = getAtomicTestingWrapper(null, null).persist().get();

    entityManager.flush();
    entityManager.clear();

    mvc.perform(post(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/launch").with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.inject_status.status_name").value("QUEUING"))
        .andExpect(jsonPath("$.inject_launched_by_user.user_name").value("Ash Ketchum"))
        .andExpect(
            jsonPath("$.inject_launched_by_user.user_email")
                .value("ash.ketchum@unittests.invalid"));
  }

  @Test
  @DisplayName("Relaunch an Atomic Testing")
  @WithMockUser(
      isAdmin = true,
      autoJoinDefaultTenant = true,
      userFirstName = "Ash",
      userLastName = "Ketchum",
      userMail = "ash.ketchum@unittests.invalid")
  void relaunchAtomicTesting() throws Exception {
    Inject atomicTesting =
        getAtomicTestingWrapper(InjectStatusFixture.createQueuingInjectStatus(), null)
            .persist()
            .get();

    String relaunchedInject =
        mvc.perform(
                post(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/relaunch").with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.inject_status.status_name").value("QUEUING"))
            .andExpect(jsonPath("$.inject_launched_by_user.user_name").value("Ash Ketchum"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    String relaunchedInjectId = JsonPath.read(relaunchedInject, "$.inject_id");
    // The relaunch deletes the original row with a native query, which leaves it in the
    // persistence context: clear it so the next by-id read goes back to the database.
    entityManager.flush();
    entityManager.clear();
    mvc.perform(get(ATOMIC_TESTING_URI + "/" + atomicTesting.getId()).with(csrf()))
        .andExpect(status().is4xxClientError());
    mvc.perform(get(ATOMIC_TESTING_URI + "/" + relaunchedInjectId).with(csrf()))
        .andExpect(status().is2xxSuccessful());
  }

  @Nested
  @DisplayName("Stop a running Atomic Testing")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  class StopAtomicTesting {

    @Test
    @DisplayName(
        "Should withdraw its agent jobs and end it in ERROR with a trace naming who stopped it")
    void given_runningAtomicTesting_should_stopIt() throws Exception {
      // Arrange
      AgentComposer.Composer agentWrapper =
          agentComposer.forAgent(
              AgentFixture.createDefaultAgentSession(executorFixture.getDefaultExecutor()));
      Inject atomicTesting =
          injectComposer
              .forInject(InjectFixture.getDefaultInject())
              .withEndpoint(
                  endpointComposer
                      .forEndpoint(EndpointFixture.createEndpoint())
                      .withAgent(agentWrapper))
              .withInjectStatus(
                  injectStatusComposer.forInjectStatus(
                      InjectStatusFixture.createPendingInjectStatus()))
              .persist()
              .get();
      AssetAgentJob job = AssetAgentJobFixture.createDefaultAssetAgentJob(agentWrapper.get());
      job.setInject(atomicTesting);
      job.setTenant(atomicTesting.getTenant());
      String jobId = assetAgentJobRepository.save(job).getId();
      entityManager.flush();
      entityManager.clear();

      // Act
      mvc.perform(post(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/stop").with(csrf()))
          .andExpect(status().is2xxSuccessful())
          .andExpect(jsonPath("$.inject_status.status_name").value("ERROR"));

      // Assert
      entityManager.flush();
      entityManager.clear();
      assertThat(assetAgentJobRepository.findById(jobId)).isEmpty();
      InjectStatus stopped =
          injectRepository.findById(atomicTesting.getId()).orElseThrow().getStatus().orElseThrow();
      assertThat(stopped.getName()).isEqualTo(ExecutionStatus.ERROR);
      assertThat(stopped.getTrackingEndDate()).isNotNull();
      assertThat(stopped.getTraces())
          .anySatisfy(
              trace -> {
                assertThat(trace.getStatus()).isEqualTo(ExecutionTraceStatus.INTERRUPTED);
                assertThat(trace.getAction()).isEqualTo(ExecutionTraceAction.COMPLETE);
                assertThat(trace.getMessage()).startsWith("Atomic testing stopped by ");
              });
    }

    @Test
    @DisplayName("Should refuse an atomic testing that is not running")
    void given_notRunningAtomicTesting_should_refuseToStopIt() throws Exception {
      // Arrange
      Inject draft = getAtomicTestingWrapper(null, null).persist().get();
      entityManager.flush();
      entityManager.clear();

      // Act and assert
      mvc.perform(post(ATOMIC_TESTING_URI + "/" + draft.getId() + "/stop").with(csrf()))
          .andExpect(status().isBadRequest());
      entityManager.flush();
      entityManager.clear();
      assertThat(
              injectRepository
                  .findById(draft.getId())
                  .orElseThrow()
                  .getStatus()
                  .map(InjectStatus::getName))
          .contains(ExecutionStatus.DRAFT);
    }
  }

  @Nested
  @WithMockUser(withCapabilities = Capability.LAUNCH_ASSESSMENT, autoJoinDefaultTenant = true)
  @DisplayName("Launch in place of an Atomic Testing that has findings")
  class LaunchInPlaceWithFindings {

    @Test
    @DisplayName(
        "Should keep the findings but detach their occurrences, so a new detection records a new one")
    void given_injectWithFindings_should_detachTheirOccurrencesAndRecordANewOneOnNextDetection()
        throws Exception {
      // Arrange
      findingComposer.reset();
      FindingComposer.Composer findingWrapper =
          findingComposer.forFinding(FindingFixture.createDefaultTextFindingWithRandomValue());
      Inject atomicTesting =
          getAtomicTestingWrapper(null, null).withFinding(findingWrapper).persist().get();
      String findingId = findingWrapper.get().getId();
      entityManager.flush();
      entityManager.clear();
      // withFinding recorded the finding's occurrence on the inject
      assertThat(findingRepository.findById(findingId)).isPresent();
      assertThat(
              findingOccurrenceRepository.findByFindingIdAndInjectId(
                  findingId, atomicTesting.getId()))
          .isPresent();

      // Act
      mvc.perform(
              post(
                      TENANT_ATOMIC_TESTING_URI + "/{injectId}/launch",
                      Tenant.DEFAULT_TENANT_UUID,
                      atomicTesting.getId())
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      entityManager.flush();
      entityManager.clear();
      assertThat(findingRepository.findById(findingId)).isPresent();
      assertThat(
              findingOccurrenceRepository.findByFindingIdAndInjectId(
                  findingId, atomicTesting.getId()))
          .isEmpty();
      // The previous occurrence stays in the finding's history, without its inject
      assertThat(occurrencesOf(findingId))
          .singleElement()
          .satisfies(occurrence -> assertThat(occurrence.getInject()).isNull());

      // A new detection on the relaunched inject records a new occurrence
      Finding finding = findingRepository.findById(findingId).orElseThrow();
      Inject relaunched = injectRepository.findById(atomicTesting.getId()).orElseThrow();
      findingOccurrenceService.recordOccurrences(
          relaunched, Instant.now(), List.of(finding), Map.of());
      entityManager.flush();
      entityManager.clear();
      assertThat(
              findingOccurrenceRepository.findByFindingIdAndInjectId(
                  findingId, atomicTesting.getId()))
          .isPresent();
      assertThat(occurrencesOf(findingId)).hasSize(2);
    }

    private List<FindingOccurrence> occurrencesOf(String findingId) {
      return entityManager
          .createQuery(
              "SELECT o FROM FindingOccurrence o WHERE o.finding.id = :findingId",
              FindingOccurrence.class)
          .setParameter("findingId", findingId)
          .getResultList();
    }
  }

  @Nested
  @WithMockUser(withCapabilities = Capability.DELETE_ASSESSMENT, autoJoinDefaultTenant = true)
  @DisplayName("Delete an Atomic Testing that has findings")
  class DeleteWithFindings {

    @Test
    @DisplayName("Should keep the findings of the inject, their occurrences losing the inject")
    void given_injectWithFindings_should_keepThemWithoutTheInject() throws Exception {
      // Arrange
      findingComposer.reset();
      FindingComposer.Composer findingWrapper =
          findingComposer.forFinding(FindingFixture.createDefaultTextFindingWithRandomValue());
      Inject atomicTesting =
          getAtomicTestingWrapper(null, null).withFinding(findingWrapper).persist().get();
      String findingId = findingWrapper.get().getId();
      entityManager.flush();
      entityManager.clear();

      // Act
      mvc.perform(
              delete(
                      TENANT_ATOMIC_TESTING_URI + "/{injectId}",
                      Tenant.DEFAULT_TENANT_UUID,
                      atomicTesting.getId())
                  .with(csrf()))
          .andExpect(status().is2xxSuccessful());

      // Assert
      entityManager.flush();
      entityManager.clear();
      assertThat(findingRepository.findById(findingId)).isPresent();
      List<FindingOccurrence> occurrences =
          entityManager
              .createQuery(
                  "SELECT o FROM FindingOccurrence o WHERE o.finding.id = :findingId",
                  FindingOccurrence.class)
              .setParameter("findingId", findingId)
              .getResultList();
      assertThat(occurrences)
          .singleElement()
          .satisfies(
              occurrence -> {
                assertThat(occurrence.getInject()).isNull();
                assertThat(occurrence.getDate()).isNotNull();
              });
    }
  }

  @Test
  @DisplayName("Set, carry over on relaunch, then clear the recurrence of an Atomic Testing")
  @WithMockUser(
      isAdmin = true,
      autoJoinDefaultTenant = true,
      userFirstName = "Misty",
      userLastName = "Waterflower",
      userMail = "misty.waterflower@unittests.invalid")
  void updateAtomicTestingRecurrence() throws Exception {
    Inject atomicTesting =
        getAtomicTestingWrapper(InjectStatusFixture.createQueuingInjectStatus(), null)
            .persist()
            .get();

    // -- SET --
    InjectRecurrenceInput input = new InjectRecurrenceInput();
    input.setRecurrence("0 30 9 * * *");
    input.setRecurrenceStart(Instant.parse("2030-01-01T00:00:00Z"));
    input.setRecurrenceEnd(Instant.parse("2030-02-01T00:00:00Z"));
    mvc.perform(
            put(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/recurrence")
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.inject_recurrence").value("0 30 9 * * *"))
        .andExpect(jsonPath("$.inject_recurrence_start").value("2030-01-01T00:00:00Z"))
        .andExpect(jsonPath("$.inject_recurrence_end").value("2030-02-01T00:00:00Z"))
        .andExpect(jsonPath("$.inject_scheduled_by_user.user_name").value("Misty Waterflower"))
        .andExpect(
            jsonPath("$.inject_scheduled_by_user.user_email")
                .value("misty.waterflower@unittests.invalid"));

    // -- RELAUNCH: the schedule (and its scheduler) follows the duplicated inject --
    String relaunchedInject =
        mvc.perform(
                post(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/relaunch").with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andExpect(jsonPath("$.inject_recurrence").value("0 30 9 * * *"))
            .andExpect(jsonPath("$.inject_scheduled_by_user.user_name").value("Misty Waterflower"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String relaunchedInjectId = JsonPath.read(relaunchedInject, "$.inject_id");

    // -- CLEAR --
    mvc.perform(
            put(ATOMIC_TESTING_URI + "/" + relaunchedInjectId + "/recurrence")
                .content(asJsonString(new InjectRecurrenceInput()))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.inject_recurrence").doesNotExist());
  }

  @Test
  @DisplayName("Refuse a recurrence the scheduler cannot parse, accept a cron or a period")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void updateAtomicTestingRecurrenceValidatesTheExpression() throws Exception {
    Inject atomicTesting =
        getAtomicTestingWrapper(InjectStatusFixture.createQueuingInjectStatus(), null)
            .persist()
            .get();
    String uri = ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/recurrence";

    // -- A Unix 5-field cron is refused with the accepted forms, and nothing is stored --
    InjectRecurrenceInput unixCron = new InjectRecurrenceInput();
    unixCron.setRecurrence("0 2 * * *");
    unixCron.setRecurrenceStart(Instant.parse("2030-01-01T00:00:00Z"));
    mvc.perform(
            put(uri)
                .content(asJsonString(unixCron))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().isBadRequest())
        .andExpect(
            jsonPath("$.message")
                .value(
                    "Unsupported recurrence expression '0 2 * * *': "
                        + RecurrenceService.ACCEPTED_RECURRENCE_FORMS));
    assertNull(injectRepository.findById(atomicTesting.getId()).orElseThrow().getRecurrence());

    // -- A Quartz 7-field cron with a year is refused too --
    InjectRecurrenceInput quartzCron = new InjectRecurrenceInput();
    quartzCron.setRecurrence("0 0 2 * * ? 2030");
    mvc.perform(
            put(uri)
                .content(asJsonString(quartzCron))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().isBadRequest());

    // -- A Spring 6-field cron is stored --
    InjectRecurrenceInput springCron = new InjectRecurrenceInput();
    springCron.setRecurrence("0 0 2 * * *");
    springCron.setRecurrenceStart(Instant.parse("2030-01-01T00:00:00Z"));
    mvc.perform(
            put(uri)
                .content(asJsonString(springCron))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.inject_recurrence").value("0 0 2 * * *"));

    // -- An ISO 8601 period is stored --
    InjectRecurrenceInput period = new InjectRecurrenceInput();
    period.setRecurrence("P1D");
    period.setRecurrenceStart(Instant.parse("2030-01-01T00:00:00Z"));
    mvc.perform(
            put(uri)
                .content(asJsonString(period))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.inject_recurrence").value("P1D"));

    // -- A blank recurrence still clears the schedule --
    InjectRecurrenceInput blank = new InjectRecurrenceInput();
    blank.setRecurrence("   ");
    mvc.perform(
            put(uri)
                .content(asJsonString(blank))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.inject_recurrence").doesNotExist());
  }

  @Test
  @DisplayName("Scheduling is Enterprise-gated with an EE-only executor, clearing is not")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void updateAtomicTestingRecurrenceWithEEExecutor() throws Exception {
    Inject atomicTesting =
        getAtomicTestingWrapper(
                InjectStatusFixture.createQueuingInjectStatus(),
                executorFixture.getCrowdstrikeExecutor())
            .persist()
            .get();

    // Setting a schedule goes through the Enterprise executor gate, exactly like a manual
    // launch: otherwise scheduling would be a licence bypass (scheduled executions do not
    // re-gate at run time).
    InjectRecurrenceInput input = new InjectRecurrenceInput();
    input.setRecurrence("0 30 9 * * *");
    mvc.perform(
            put(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/recurrence")
                .content(asJsonString(input))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));

    // Clearing a schedule is never gated.
    mvc.perform(
            put(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/recurrence")
                .content(asJsonString(new InjectRecurrenceInput()))
                .contentType(MediaType.APPLICATION_JSON)
                .with(csrf()))
        .andExpect(status().is2xxSuccessful())
        .andExpect(jsonPath("$.inject_recurrence").doesNotExist());
  }

  @Nested
  @DisplayName("Credential references")
  class CredentialReferences {

    @Autowired private CredentialSecretReferenceRepository credentialSecretReferenceRepository;

    private CredentialSecretReference persistDefaultTenantCredential() {
      CredentialSecretReference credential =
          credentialSecretReferenceRepository.save(
              CredentialFixture.createDefaultUsernameCredentialReference(
                  new Tenant(Tenant.DEFAULT_TENANT_UUID)));
      entityManager.flush();
      return credential;
    }

    private AtomicTestingInput atomicTestingWithCredentials(List<String> credentialIds) {
      AtomicTestingInput input = InjectFixture.createAtomicTesting("credentials", null);
      input.setSecretReferences(credentialIds);
      return input;
    }

    private String saveAtomicTesting(
        MockHttpServletRequestBuilder request, AtomicTestingInput input, ResultMatcher expected)
        throws Exception {
      return mvc.perform(
              request
                  .contentType(MediaType.APPLICATION_JSON)
                  .accept(MediaType.APPLICATION_JSON)
                  .content(asJsonString(input))
                  .with(csrf()))
          .andExpect(expected)
          .andReturn()
          .getResponse()
          .getContentAsString();
    }

    private List<String> persistedCredentialIds(String injectId) {
      entityManager.flush();
      entityManager.clear();
      return injectRepository.findById(injectId).orElseThrow().getSecretReferences().stream()
          .map(SecretReference::getId)
          .toList();
    }

    @Test
    @DisplayName("given_credentialOfTheInjectTenant_should_persistIt")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_credentialOfTheInjectTenant_should_persistIt() throws Exception {
      // Arrange
      CredentialSecretReference credential = persistDefaultTenantCredential();

      // Act
      String response =
          saveAtomicTesting(
              post(ATOMIC_TESTING_URI),
              atomicTestingWithCredentials(List.of(credential.getId())),
              status().is2xxSuccessful());

      // Assert
      String injectId = JsonPath.read(response, "$.inject_id");
      assertThat(persistedCredentialIds(injectId)).containsExactly(credential.getId());
    }

    @Test
    @DisplayName("given_credentialsRemovedOnUpdate_should_detachThem")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_credentialsRemovedOnUpdate_should_detachThem() throws Exception {
      // Arrange
      CredentialSecretReference credential = persistDefaultTenantCredential();
      String created =
          saveAtomicTesting(
              post(ATOMIC_TESTING_URI),
              atomicTestingWithCredentials(List.of(credential.getId())),
              status().is2xxSuccessful());
      String injectId = JsonPath.read(created, "$.inject_id");

      // Act
      saveAtomicTesting(
          put(ATOMIC_TESTING_URI + "/" + injectId),
          atomicTestingWithCredentials(List.of()),
          status().is2xxSuccessful());

      // Assert
      assertThat(persistedCredentialIds(injectId)).isEmpty();
    }

    @Test
    @DisplayName("given_unknownCredential_should_beIgnored")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    void given_unknownCredential_should_beIgnored() throws Exception {
      // Act
      String response =
          saveAtomicTesting(
              post(ATOMIC_TESTING_URI),
              atomicTestingWithCredentials(List.of(UUID.randomUUID().toString())),
              status().is2xxSuccessful());

      // Assert
      String injectId = JsonPath.read(response, "$.inject_id");
      assertThat(persistedCredentialIds(injectId)).isEmpty();
    }
  }

  @Nested
  @DisplayName("Lock Atomic testing EE feature")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  class LockAtomicTestingEEFeature {

    @Test
    @DisplayName("Throw license restricted error when launch with crowdstrike")
    void given_crowdstrike_should_not_LaunchAtomicTesting() throws Exception {
      Inject atomicTesting =
          getAtomicTestingWrapper(null, executorFixture.getCrowdstrikeExecutor()).persist().get();

      mvc.perform(post(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/launch").with(csrf()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
    }

    @Test
    @DisplayName("Throw license restricted error when relaunch with Tanium")
    void given_tanium_should_not_relaunchAtomicTesting() throws Exception {
      Inject atomicTesting =
          getAtomicTestingWrapper(
                  InjectStatusFixture.createQueuingInjectStatus(),
                  executorFixture.getTaniumExecutor())
              .persist()
              .get();

      mvc.perform(post(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/relaunch").with(csrf()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
    }

    @Test
    @DisplayName("Throw license restricted error when relaunch with Sentinel One")
    void given_sentinelone_should_not_relaunchAtomicTesting() throws Exception {
      Inject atomicTesting =
          getAtomicTestingWrapper(
                  InjectStatusFixture.createQueuingInjectStatus(),
                  executorFixture.getSentineloneExecutor())
              .persist()
              .get();

      mvc.perform(post(ATOMIC_TESTING_URI + "/" + atomicTesting.getId() + "/relaunch").with(csrf()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.message").value("LICENSE_RESTRICTION"));
    }
  }

  @Test
  @DisplayName("Get the payload of an atomic testing")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  void findPayloadOutputByInjectId() throws Exception {
    String response =
        mvc.perform(
                get(ATOMIC_TESTING_URI
                        + "/"
                        + INJECT_WITH_STATUS_AND_COMMAND_LINES.getId()
                        + "/payload")
                    .accept(MediaType.APPLICATION_JSON)
                    .with(csrf()))
            .andExpect(status().is2xxSuccessful())
            .andReturn()
            .getResponse()
            .getContentAsString();
    // -- ASSERT --
    assertEquals("", response);
  }

  @Nested
  @DisplayName("Expectation results computation")
  @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
  public class ExpectationResultsComputation {

    @Nested
    @DisplayName("When target has multiple sets of expectations and must be merged")
    public class WhenTargetHasMultipleSetsOfExpectationsAndMerged {

      @Test
      @DisplayName("Merged expectations have superset of results of all expectations of same type")
      public void mergedExpectationsHaveSupersetOfExpectationsAndMerged() throws Exception {
        List<InjectExpectationResult> resultSet1 =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .score(100.0)
                    .sourceName("test collector")
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(20.0)
                    .sourceName("test SIEM")
                    .sourceAssetId("security platform asset id")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .result("Meh...")
                    .date(Instant.now())
                    .build());

        List<InjectExpectationResult> resultSet2 =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(100.0)
                    .sourceName("test collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(40.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh better...")
                    .date(Instant.now())
                    .build());

        EndpointComposer.Composer endpointWrapper =
            endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist();
        BaseInjectExpectation detection1 =
            InjectExpectationFixture.createExpectationWithTypeAndStatus(
                BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
        detection1.setResults(resultSet1);
        BaseInjectExpectation detection2 =
            InjectExpectationFixture.createExpectationWithTypeAndStatus(
                BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
        detection2.setResults(resultSet2);
        InjectComposer.Composer injectWrapper =
            injectComposer
                .forInject(InjectFixture.getDefaultInject())
                .withEndpoint(endpointWrapper)
                .withExpectation(
                    injectExpectationComposer
                        .forExpectation(detection1)
                        .withEndpoint(endpointWrapper))
                .withExpectation(
                    injectExpectationComposer
                        .forExpectation(detection2)
                        .withEndpoint(endpointWrapper));

        injectWrapper.persist();

        entityManager.flush();
        entityManager.flush();

        String response =
            mvc.perform(
                    get(ATOMIC_TESTING_URI
                            + "/"
                            + injectWrapper.get().getId()
                            + "/target_results/"
                            + endpointWrapper.get().getId()
                            + "/types/ASSETS/merged")
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();

        List<InjectExpectationResult> expectedSuperset =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(100.0)
                    .sourceName("test collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(20.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(40.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh better...")
                    .date(Instant.now())
                    .build());

        assertThatJson(response)
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths(
                "[*].inject_expectation_results[*].date",
                "[*].inject_expectation_results[*].inject_expectation_result_created_at",
                "[*].inject_expectation_results[*].inject_expectation_result_updated_at",
                "[*].inject_expectation_results[*].inject_expectation_id")
            .node("[0].inject_expectation_results")
            .isEqualTo(mapper.writeValueAsString(expectedSuperset));
        assertThatJson(response).node("[0].inject_expectation_score").isEqualTo("100.0");
      }

      @Test
      @DisplayName("Merged expectations are separated by type")
      public void mergedExpectationsAreSeparatedByType() throws Exception {

        // DETECTION
        List<InjectExpectationResult> detectionResultSet1 =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(100.0)
                    .sourceName("test collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(20.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build());

        List<InjectExpectationResult> detectionResultSet2 =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(100.0)
                    .sourceName("test collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(40.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh better...")
                    .date(Instant.now())
                    .build());

        BaseInjectExpectation detection1 =
            InjectExpectationFixture.createExpectationWithTypeAndStatus(
                BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
        detection1.setResults(detectionResultSet1);
        detection1.setExpectedScore(100.0);
        BaseInjectExpectation detection2 =
            InjectExpectationFixture.createExpectationWithTypeAndStatus(
                BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
        detection2.setResults(detectionResultSet2);
        detection2.setExpectedScore(100.0);

        // PREVENTION

        List<InjectExpectationResult> preventionResultSet1 =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(0.0)
                    .sourceName("test collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(17.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build());

        List<InjectExpectationResult> preventionResultSet2 =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(0.0)
                    .sourceName("test collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(32.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh better...")
                    .date(Instant.now())
                    .build());

        BaseInjectExpectation prevention1 =
            InjectExpectationFixture.createExpectationWithTypeAndStatus(
                BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
        prevention1.setResults(preventionResultSet1);
        prevention1.setExpectedScore(100.0);
        BaseInjectExpectation prevention2 =
            InjectExpectationFixture.createExpectationWithTypeAndStatus(
                BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
        prevention2.setResults(preventionResultSet2);
        prevention2.setExpectedScore(100.0);

        EndpointComposer.Composer endpointWrapper =
            endpointComposer.forEndpoint(EndpointFixture.createEndpoint()).persist();
        InjectComposer.Composer injectWrapper =
            injectComposer
                .forInject(InjectFixture.getDefaultInject())
                .withEndpoint(endpointWrapper)
                .withExpectation(
                    injectExpectationComposer
                        .forExpectation(detection1)
                        .withEndpoint(endpointWrapper))
                .withExpectation(
                    injectExpectationComposer
                        .forExpectation(detection2)
                        .withEndpoint(endpointWrapper))
                .withExpectation(
                    injectExpectationComposer
                        .forExpectation(prevention1)
                        .withEndpoint(endpointWrapper))
                .withExpectation(
                    injectExpectationComposer
                        .forExpectation(prevention2)
                        .withEndpoint(endpointWrapper));

        injectWrapper.persist();

        entityManager.flush();
        entityManager.flush();

        String response =
            mvc.perform(
                    get(ATOMIC_TESTING_URI
                            + "/"
                            + injectWrapper.get().getId()
                            + "/target_results/"
                            + endpointWrapper.get().getId()
                            + "/types/ASSETS/merged")
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();

        List<InjectExpectationResult> expectedDetectionSuperset =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(100.0)
                    .sourceName("test collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(20.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(40.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh better...")
                    .date(Instant.now())
                    .build());

        List<InjectExpectationResult> expectedPreventionSuperset =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(0.0)
                    .sourceName("test collector")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(17.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(32.0)
                    .sourceName("test SIEM")
                    .sourcePlatform(SecurityPlatform.SECURITY_PLATFORM_TYPE.EDR.name())
                    .sourceAssetId("security platform asset id")
                    .result("Meh better...")
                    .date(Instant.now())
                    .build());

        List<List<Object>> detectionResultsByType =
            JsonPath.read(
                response,
                "$[?(@.inject_expectation_type == 'DETECTION')].inject_expectation_results");
        assertFalse(detectionResultsByType.isEmpty());
        assertThatJson(mapper.writeValueAsString(detectionResultsByType.getFirst()))
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths(
                "[*].date",
                "[*].inject_expectation_result_created_at",
                "[*].inject_expectation_result_updated_at",
                "[*].inject_expectation_id")
            .isEqualTo(mapper.writeValueAsString(expectedDetectionSuperset));

        List<Double> detectionScoresByType =
            JsonPath.read(
                response,
                "$[?(@.inject_expectation_type == 'DETECTION')].inject_expectation_score");
        assertFalse(detectionScoresByType.isEmpty());
        assertEquals(100.0, detectionScoresByType.getFirst());

        List<List<Object>> preventionResultsByType =
            JsonPath.read(
                response,
                "$[?(@.inject_expectation_type == 'PREVENTION')].inject_expectation_results");
        assertFalse(preventionResultsByType.isEmpty());
        assertThatJson(mapper.writeValueAsString(preventionResultsByType.getFirst()))
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths(
                "[*].date",
                "[*].inject_expectation_result_created_at",
                "[*].inject_expectation_result_updated_at",
                "[*].inject_expectation_id")
            .isEqualTo(mapper.writeValueAsString(expectedPreventionSuperset));
      }

      @Test
      @DisplayName("Merged expectations agents from an asset")
      public void mergedExpectationsAgentsFromAsset() throws Exception {

        // DETECTION
        List<InjectExpectationResult> detectionResultSet1 =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(100.0)
                    .sourceName("test collector")
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(20.0)
                    .sourceName("test SIEM")
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build());

        BaseInjectExpectation detection1 =
            InjectExpectationFixture.createExpectationWithTypeAndStatus(
                BaseInjectExpectation.EXPECTATION_TYPE.DETECTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
        detection1.setResults(detectionResultSet1);
        detection1.setExpectedScore(100.0);

        // PREVENTION
        List<InjectExpectationResult> preventionResultSet1 =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(0.0)
                    .sourceName("test collector")
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(17.0)
                    .sourceName("test SIEM")
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build());

        BaseInjectExpectation prevention1 =
            InjectExpectationFixture.createExpectationWithTypeAndStatus(
                BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION,
                BaseInjectExpectation.EXPECTATION_STATUS.SUCCESS);
        prevention1.setResults(preventionResultSet1);
        prevention1.setExpectedScore(100.0);

        AgentComposer.Composer agentWrapper =
            agentComposer.forAgent(AgentFixture.createDefaultAgentService());
        EndpointComposer.Composer endpointWrapper =
            endpointComposer
                .forEndpoint(EndpointFixture.createEndpoint())
                .withAgent(agentWrapper)
                .persist();
        InjectComposer.Composer injectWrapper =
            injectComposer
                .forInject(InjectFixture.getDefaultInject())
                .withEndpoint(endpointWrapper)
                .withExpectation(
                    injectExpectationComposer
                        .forExpectation(detection1)
                        .withEndpoint(endpointWrapper)
                        .withAgent(agentWrapper))
                .withExpectation(
                    injectExpectationComposer
                        .forExpectation(prevention1)
                        .withEndpoint(endpointWrapper)
                        .withAgent(agentWrapper));

        injectWrapper.persist();

        entityManager.flush();
        entityManager.flush();

        String responseDetection =
            mvc.perform(
                    get(ATOMIC_TESTING_URI
                            + "/"
                            + injectWrapper.get().getId()
                            + "/target_results/"
                            + endpointWrapper.get().getId()
                            + "/asset_with_agents?expectationType="
                            + BaseInjectExpectation.EXPECTATION_TYPE.DETECTION)
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();

        List<InjectExpectationResult> expectedDetectionSuperset =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(100.0)
                    .sourceName("test collector")
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(20.0)
                    .sourceName("test SIEM")
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build());

        assertThatJson(responseDetection)
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths(
                "[*].inject_expectation_results[*].date",
                "[*].inject_expectation_results[*].inject_expectation_result_created_at",
                "[*].inject_expectation_results[*].inject_expectation_result_updated_at",
                "[*].inject_expectation_results[*].inject_expectation_id")
            .node("[0].inject_expectation_results")
            .isEqualTo(mapper.writeValueAsString(expectedDetectionSuperset));
        assertThatJson(responseDetection)
            .node("[0].inject_expectation_type")
            .isEqualTo(BaseInjectExpectation.EXPECTATION_TYPE.DETECTION.name());
        assertThatJson(responseDetection).node("[0].inject_expectation_score").isEqualTo("100.0");

        String responsePrevention =
            mvc.perform(
                    get(ATOMIC_TESTING_URI
                            + "/"
                            + injectWrapper.get().getId()
                            + "/target_results/"
                            + endpointWrapper.get().getId()
                            + "/asset_with_agents?expectationType="
                            + BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION)
                        .accept(MediaType.APPLICATION_JSON)
                        .with(csrf()))
                .andExpect(status().is2xxSuccessful())
                .andReturn()
                .getResponse()
                .getContentAsString();

        List<InjectExpectationResult> expectedPreventionSuperset =
            List.of(
                InjectExpectationResult.builder()
                    .sourceId("collector id")
                    .sourceType("collector")
                    .score(0.0)
                    .sourceName("test collector")
                    .sourceAssetId("security platform asset id")
                    .result("Success")
                    .date(Instant.now())
                    .build(),
                InjectExpectationResult.builder()
                    .sourceId("siem id")
                    .sourceType("security-platform")
                    .score(17.0)
                    .sourceName("test SIEM")
                    .sourceAssetId("security platform asset id")
                    .result("Meh...")
                    .date(Instant.now())
                    .build());

        assertThatJson(responsePrevention)
            .when(Option.IGNORING_ARRAY_ORDER)
            .whenIgnoringPaths(
                "[*].inject_expectation_results[*].date",
                "[*].inject_expectation_results[*].inject_expectation_result_created_at",
                "[*].inject_expectation_results[*].inject_expectation_result_updated_at",
                "[*].inject_expectation_results[*].inject_expectation_id")
            .node("[0].inject_expectation_results")
            .isEqualTo(mapper.writeValueAsString(expectedPreventionSuperset));
        assertThatJson(responsePrevention)
            .node("[0].inject_expectation_type")
            .isEqualTo(BaseInjectExpectation.EXPECTATION_TYPE.PREVENTION.name());
        assertThatJson(responsePrevention).node("[0].inject_expectation_score").isEqualTo("100.0");
      }
    }
  }

  @Nested
  @DisplayName("Tenant Isolation")
  @WithMockUser(
      withCapabilities = {
        Capability.MANAGE_ASSESSMENT,
        Capability.ACCESS_ASSESSMENT,
        Capability.DELETE_ASSESSMENT
      })
  class TenantIsolation {

    @Autowired private TenantIsolationTestHelper tenantIsolationHelper;

    private Inject createInjectInTenant(Tenant tenant) {
      Inject inject = InjectFixture.getDefaultInject();
      inject.setTenant(tenant);
      Inject persisted = injectComposer.forInject(inject).persist().get();
      entityManager.flush();
      entityManager.clear();
      return persisted;
    }

    @Test
    @DisplayName("AtomicTesting created in tenant X should NOT be readable from tenant Y")
    void given_atomicTestingInTenantX_should_notBeReadableFromTenantY() throws Exception {
      // -------- Arrange --------
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.ACCESS_ASSESSMENT));

      Inject inject = createInjectInTenant(tenantX);

      // -------- Act --------
      int responseStatus =
          mvc.perform(
                  get("/api/tenants/" + tenantY.getId() + "/atomic-testings/" + inject.getId())
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      // -------- Assert --------
      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    @DisplayName("AtomicTesting created in tenant X should be readable from tenant X")
    void given_atomicTestingInTenantX_should_beReadableFromTenantX() throws Exception {
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));

      Inject inject = createInjectInTenant(tenantX);

      mvc.perform(
              get("/api/tenants/" + tenantX.getId() + "/atomic-testings/" + inject.getId())
                  .accept(MediaType.APPLICATION_JSON)
                  .with(csrf()))
          .andExpect(status().isOk());
    }

    @Test
    @DisplayName("AtomicTesting search in tenant Y should NOT return results from tenant X")
    void given_atomicTestingInTenantX_should_notAppearInTenantYSearch() throws Exception {
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X", Set.of(Capability.MANAGE_ASSESSMENT, Capability.ACCESS_ASSESSMENT));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y", Set.of(Capability.ACCESS_ASSESSMENT));

      Inject inject = createInjectInTenant(tenantX);

      SearchPaginationInput searchInput = PaginationFixture.simpleTextSearch(inject.getTitle());

      String searchResponse =
          mvc.perform(
                  post("/api/tenants/" + tenantY.getId() + "/atomic-testings/search")
                      .content(asJsonString(searchInput))
                      .contentType(MediaType.APPLICATION_JSON)
                      .accept(MediaType.APPLICATION_JSON)
                      .with(csrf()))
              .andExpect(status().is2xxSuccessful())
              .andReturn()
              .getResponse()
              .getContentAsString();

      assertEquals(Integer.valueOf(0), JsonPath.read(searchResponse, "$.totalElements"));
    }

    @Test
    @DisplayName("AtomicTesting created in tenant X should NOT be deletable from tenant Y")
    void given_atomicTestingInTenantX_should_notBeDeletableFromTenantY() throws Exception {
      Tenant tenantX =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant X",
              Set.of(
                  Capability.MANAGE_ASSESSMENT,
                  Capability.ACCESS_ASSESSMENT,
                  Capability.DELETE_ASSESSMENT));
      Tenant tenantY =
          tenantIsolationHelper.createTenantWithCapabilities(
              "Tenant Y",
              Set.of(
                  Capability.MANAGE_ASSESSMENT,
                  Capability.ACCESS_ASSESSMENT,
                  Capability.DELETE_ASSESSMENT));

      Inject inject = createInjectInTenant(tenantX);

      int responseStatus =
          mvc.perform(
                  delete("/api/tenants/" + tenantY.getId() + "/atomic-testings/" + inject.getId())
                      .with(csrf()))
              .andReturn()
              .getResponse()
              .getStatus();

      assertThat(responseStatus).isEqualTo(HttpStatus.NOT_FOUND.value());
    }
  }
}
