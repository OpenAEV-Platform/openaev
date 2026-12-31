package io.openaev.rest.inject;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static io.openaev.utils.JsonTestUtils.asJsonString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.openaev.IntegrationTest;
import io.openaev.database.model.Communication;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.CommunicationRepository;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.CommunicationFixture;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.mockUser.WithMockUser;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.EntityManager;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@WithMockUser(isAdmin = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Simulation light inject list")
class SimulationInjectSimpleListTest extends IntegrationTest {

  private static final String INJECT_WITH_MAILS = "Inject with mails";
  private static final String INJECT_WITHOUT_MAIL = "Inject without mail";

  @Autowired private MockMvc mvc;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private CommunicationRepository communicationRepository;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private EntityManager entityManager;

  private Exercise exercise;

  @BeforeEach
  void setUp() {
    exerciseComposer.reset();
    injectComposer.reset();
  }

  @AfterEach
  void tearDown() {
    exerciseComposer.reset();
    injectComposer.reset();
  }

  private void givenSimulationWithMails() throws Exception {
    tenantHelper.attachCurrentUserToTenant(Tenant.DEFAULT_TENANT_UUID);
    Inject injectWithMails = InjectFixture.getDefaultInject();
    injectWithMails.setTitle(INJECT_WITH_MAILS);
    Inject injectWithoutMail = InjectFixture.getDefaultInject();
    injectWithoutMail.setTitle(INJECT_WITHOUT_MAIL);
    exercise =
        exerciseComposer
            .forExercise(ExerciseFixture.createDefaultExercise())
            .withInject(injectComposer.forInject(injectWithMails))
            .withInject(injectComposer.forInject(injectWithoutMail))
            .persist()
            .get();
    Communication readMail = CommunicationFixture.createDefaultCommunication(injectWithMails);
    readMail.setAck(true);
    communicationRepository.saveAll(
        List.of(
            readMail,
            CommunicationFixture.createDefaultCommunication(injectWithMails),
            CommunicationFixture.createDefaultCommunication(injectWithMails)));
    entityManager.flush();
  }

  private static void assertMailCounts(String response, String injectsPath) {
    assertThat(mailCounts(response, injectsPath, INJECT_WITH_MAILS)).containsExactly(3, 2);
    assertThat(mailCounts(response, injectsPath, INJECT_WITHOUT_MAIL)).containsExactly(0, 0);
  }

  private static List<Integer> mailCounts(String response, String injectsPath, String title) {
    String inject = injectsPath + "[?(@.inject_title == '" + title + "')]";
    List<Integer> number = JsonPath.read(response, inject + ".inject_communications_number");
    List<Integer> notRead =
        JsonPath.read(response, inject + ".inject_communications_not_ack_number");
    return Arrays.asList(number.getFirst(), notRead.getFirst());
  }

  @Nested
  @DisplayName("Mail counts")
  class MailCounts {

    @Test
    @DisplayName("given_injectsWithAndWithoutMails_should_returnTheirMailCounts")
    void given_injectsWithAndWithoutMails_should_returnTheirMailCounts() throws Exception {
      // Arrange
      givenSimulationWithMails();

      // Act
      String response =
          mvc.perform(get(EXERCISE_URI + "/" + exercise.getId() + "/injects/simple"))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertMailCounts(response, "$");
    }

    @Test
    @DisplayName("given_injectsWithAndWithoutMails_should_returnTheirMailCountsInAPage")
    void given_injectsWithAndWithoutMails_should_returnTheirMailCountsInAPage() throws Exception {
      // Arrange
      givenSimulationWithMails();
      SearchPaginationInput input = new SearchPaginationInput();
      input.setPage(0);
      input.setSize(20);

      // Act
      String response =
          mvc.perform(
                  post(EXERCISE_URI + "/" + exercise.getId() + "/injects/simple")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(asJsonString(input))
                      .with(csrf()))
              .andExpect(status().isOk())
              .andReturn()
              .getResponse()
              .getContentAsString();

      // Assert
      assertMailCounts(response, "$.content");
    }
  }
}
