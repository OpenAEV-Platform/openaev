package io.openaev.rest.stream;

import static io.openaev.rest.exercise.ExerciseApi.EXERCISE_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.openaev.IntegrationTest;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.audit.ModelBaseListener;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Tenant;
import io.openaev.service.StreamService;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.mockUser.WithMockUser;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.Disposable;

/**
 * The native delete of a simulation fires no entity lifecycle event, so the service publishes the
 * delete event of the simulation itself. It carries the tenant of the simulation, and the stream
 * delivers it to the consumers of that tenant only.
 *
 * <p>The call is sent on the non-prefixed route with no {@code X-Tenant-Ids} header, by a caller
 * who is a member of the default tenant and of the tenant of the simulation.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@RecordApplicationEvents
@DisplayName("The deletion of a simulation reaches the stream")
class SimulationDeletionStreamTest extends IntegrationTest {

  @Autowired private MockMvc mvc;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private InjectComposer injectComposer;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private StreamService streamService;
  @Autowired private EntityManager manager;
  @Autowired private ApplicationEvents applicationEvents;

  @BeforeEach
  void before() {
    exerciseComposer.reset();
    injectComposer.reset();
  }

  private String simulationOf(String tenantId) {
    Exercise simulation = ExerciseFixture.createDefaultExercise();
    simulation.setTenant(new Tenant(tenantId));
    String simulationId =
        exerciseComposer
            .forExercise(simulation)
            .withInject(injectComposer.forInject(InjectFixture.getDefaultInject()))
            .persist()
            .get()
            .getId();
    manager.flush();
    manager.clear();
    return simulationId;
  }

  private BaseEvent deleteSimulation(String simulationId) throws Exception {
    applicationEvents.clear();
    mvc.perform(delete(EXERCISE_URI + "/" + simulationId).with(csrf())).andExpect(status().isOk());
    manager.flush();
    List<BaseEvent> events =
        applicationEvents.stream(BaseEvent.class)
            .filter(event -> ModelBaseListener.DATA_DELETE.equals(event.getType()))
            .filter(event -> event.getInstance() instanceof Exercise)
            .toList();
    assertThat(events).hasSize(1);
    return events.getFirst();
  }

  @Nested
  @DisplayName("Deletion of a simulation of a tenant that is not the default one")
  class Deletion {

    @Test
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given a simulation, should publish its delete event in its tenant")
    void given_simulation_should_publishItsDeleteEventInItsTenant() throws Exception {
      // Arrange
      String tenantId = tenantHelper.createTenantWithCurrentUser("simulation-delete-b").getId();
      assertThat(tenantId).isNotEqualTo(Tenant.DEFAULT_TENANT_UUID);
      String simulationId = simulationOf(tenantId);

      // Act
      BaseEvent event = deleteSimulation(simulationId);

      // Assert
      assertThat(event.getInstance().getId()).isEqualTo(simulationId);
      assertThat(event.getSchema()).isEqualTo("exercises");
      assertThat(event.getAttributeId()).isEqualTo("exercise_id");
      assertThat(event.getTenantId()).isEqualTo(tenantId);
      assertThat(event.isListened()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    @WithMockUser(isAdmin = true, autoJoinDefaultTenant = true)
    @DisplayName("given consumers of two tenants, should stream the delete to the tenant only")
    void given_consumersOfTwoTenants_should_streamTheDeleteToTheTenantOnly() throws Exception {
      // Arrange
      String tenantId = tenantHelper.createTenantWithCurrentUser("simulation-delete-b").getId();
      String simulationId = simulationOf(tenantId);
      List<Object> receivedByTenant = new ArrayList<>();
      List<Object> receivedByDefault = new ArrayList<>();
      Disposable ofTenant =
          streamService.makeDataFlux("deletion-b", tenantId).subscribe(receivedByTenant::add);
      Disposable ofDefault =
          streamService
              .makeDataFlux("deletion-default", Tenant.DEFAULT_TENANT_UUID)
              .subscribe(receivedByDefault::add);
      BaseEvent event = deleteSimulation(simulationId);

      // Act: the listener of the stream, called on this thread, with no commit
      StreamService listener = AopTestUtils.getUltimateTargetObject(streamService);
      try {
        listener.listenDatabaseUpdate(event);
      } finally {
        ofTenant.dispose();
        ofDefault.dispose();
      }

      // Assert
      assertThat(receivedByDefault).isEmpty();
      assertThat(receivedByTenant).hasSize(1);
      BaseEvent delivered = ((ServerSentEvent<BaseEvent>) receivedByTenant.getFirst()).data();
      assertThat(delivered.getType()).isEqualTo(ModelBaseListener.DATA_DELETE);
      assertThat(delivered.getInstanceData().get("exercise_id").asText()).isEqualTo(simulationId);
    }
  }
}
