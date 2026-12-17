package io.openaev.rest.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Injector;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.InjectRepository;
import io.openaev.execution.ExecutableInject;
import io.openaev.healthcheck.utils.HealthCheckUtils;
import io.openaev.helper.InjectHelper;
import io.openaev.injectors.email.EmailContract;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.scheduler.jobs.InjectsExecutionJob;
import io.openaev.utils.fixtures.ExerciseFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.InjectorContractFixture;
import io.openaev.utils.fixtures.InjectorFixture;
import io.openaev.utils.fixtures.TeamFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utils.fixtures.composers.ExerciseComposer;
import io.openaev.utils.fixtures.composers.InjectComposer;
import io.openaev.utils.fixtures.composers.TeamComposer;
import io.openaev.utils.fixtures.composers.UserComposer;
import io.openaev.utils.mockUser.WithMockUser;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@WithMockUser(isAdmin = true)
@RecordApplicationEvents
@DisplayName("Stream events of an executed inject")
class ReproInjectTypeStreamTest extends IntegrationTest {

  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantScopedJobRunner runner;
  @Autowired private InjectRepository injectRepository;
  @Autowired private InjectComposer injectComposer;
  @Autowired private ExerciseComposer exerciseComposer;
  @Autowired private TeamComposer teamComposer;
  @Autowired private UserComposer userComposer;
  @Autowired private InjectorContractFixture injectorContractFixture;
  @Autowired private InjectorFixture injectorFixture;
  @Autowired private InjectHelper injectHelper;
  @Autowired private InjectsExecutionJob job;
  @Autowired private ObjectMapper mapper;
  @Autowired private ApplicationEvents events;
  @MockitoSpyBean private HealthCheckUtils healthCheckUtils;

  @Test
  @DisplayName("Every stream event of an executed inject should carry the type of its injector")
  void given_executedEmailInject_should_carryTheInjectTypeInEveryStreamEvent() throws Exception {
    // Arrange
    String tenant = Tenant.DEFAULT_TENANT_UUID;
    String injectId =
        tenantTx.execute(
            TxCtx.forTenant(tenant),
            () -> {
              UserComposer.Composer u = userComposer.forUser(UserFixture.getUserWithDefaultEmail());
              TeamComposer.Composer team =
                  teamComposer.forTeam(TeamFixture.getDefaultTeam()).withUser(u);
              Exercise exercise =
                  exerciseComposer
                      .forExercise(
                          ExerciseFixture.createRunningAttackExercise(
                              Instant.now().minus(1, ChronoUnit.MINUTES)))
                      .withTeam(team)
                      .withTeamUsers()
                      .persist()
                      .get();
              InjectorContract contract = injectorContractFixture.getWellKnownSingleEmailContract();
              Injector emailInjector = injectorFixture.getWellKnownEmailInjector(true);
              contract.addInjector(emailInjector);
              Inject inject =
                  injectComposer
                      .forInject(InjectFixture.getInjectForEmailContract(contract))
                      .withTeam(team)
                      .persist()
                      .get();
              inject.setExercise(exercise);
              inject.setInjector(emailInjector);
              injectRepository.save(inject);
              return inject.getId();
            });
    doReturn(List.of()).when(healthCheckUtils).runContentChecks(any(Inject.class));
    Method executeInject =
        InjectsExecutionJob.class.getDeclaredMethod("executeInject", ExecutableInject.class);
    executeInject.setAccessible(true);

    // Act
    runner.runInTenant(
        tenant,
        () -> {
          try {
            executeInject.invoke(job, injectHelper.executableInject(injectId).orElseThrow());
          } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
          }
        });

    // Assert
    List<BaseEvent> injectEvents =
        events.stream(BaseEvent.class)
            .filter(e -> e.getInstance() instanceof Inject)
            .filter(e -> injectId.equals(e.getInstance().getId()))
            .toList();
    assertThat(injectEvents).as("the execution publishes events for the inject").isNotEmpty();
    for (BaseEvent event : injectEvents) {
      JsonNode atPublication = event.getInstanceData();
      assertThat(atPublication.path("inject_type").asText(null))
          .as("inject_type of the %s event as published", event.getType())
          .isEqualTo(EmailContract.TYPE);
      JsonNode reserialized = mapper.valueToTree(event.getInstance());
      assertThat(reserialized.path("inject_type").asText(null))
          .as("inject_type of the %s event serialized again", event.getType())
          .isEqualTo(EmailContract.TYPE);
    }
  }
}
