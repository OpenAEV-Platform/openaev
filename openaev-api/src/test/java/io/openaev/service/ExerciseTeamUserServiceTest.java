package io.openaev.service;

import static io.openaev.utils.fixtures.ExerciseFixture.createDefaultCrisisExercise;
import static io.openaev.utils.fixtures.ExerciseTeamUserFixture.createExerciseTeamUser;
import static io.openaev.utils.fixtures.TeamFixture.getDefaultTeam;
import static io.openaev.utils.fixtures.UserFixture.getUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.IntegrationTest;
import io.openaev.database.model.Exercise;
import io.openaev.database.model.ExerciseTeamUser;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ExerciseRepository;
import io.openaev.database.repository.ExerciseTeamUserRepository;
import io.openaev.database.repository.TeamRepository;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utilstest.RabbitMQTestListener;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestExecutionListeners;

@SpringBootTest
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@ExtendWith(MockitoExtension.class)
class ExerciseTeamUserServiceTest extends IntegrationTest {

  @Mock private ExerciseTeamUserRepository exerciseTeamUserRepository;
  @Mock private ExerciseRepository exerciseRepository;
  @Mock private TeamRepository teamRepository;
  @Mock private TenantUserService tenantUserService;

  @InjectMocks private ExerciseTeamUserService exerciseTeamUserService;

  private static final String SIMULATION_TENANT_ID = "tenant-1";

  @Captor private ArgumentCaptor<ExerciseTeamUser> teamUserCaptor;

  @Captor private ArgumentCaptor<List<ExerciseTeamUser>> teamUserListCaptor;

  @Test
  void given_validParameters_should_createExerciseTeamUserSuccessfully() {
    // -- ARRANGE --
    Exercise exercise = createDefaultCrisisExercise();
    Team team = getDefaultTeam();
    User user = getUser();

    // -- ACT --
    exerciseTeamUserService.createExerciseTeamUser(exercise, team, user);

    // -- ASSERT --
    verify(exerciseTeamUserRepository).save(teamUserCaptor.capture());
    ExerciseTeamUser captured = teamUserCaptor.getValue();
    assertEquals(exercise, captured.getExercise());
    assertEquals(team, captured.getTeam());
    assertEquals(user, captured.getUser());
  }

  @Test
  void given_multipleSourceTeamUsers_should_duplicateAllForTargetExercise() {
    // -- ARRANGE --
    Exercise sourceExercise = createDefaultCrisisExercise();
    Exercise targetExercise = createDefaultCrisisExercise();
    Team team = getDefaultTeam();
    User user1 = getUser("User1", "Last1", "user1@test.invalid");
    User user2 = getUser("User2", "Last2", "user2@test.invalid");

    ExerciseTeamUser source1 = createExerciseTeamUser(sourceExercise, team, user1);
    ExerciseTeamUser source2 = createExerciseTeamUser(sourceExercise, team, user2);

    // -- ACT --
    exerciseTeamUserService.duplicateTeamUsers(
        targetExercise, List.of(source1, source2), new HashMap<>());

    // -- ASSERT --
    verify(exerciseTeamUserRepository).saveAll(teamUserListCaptor.capture());
    List<ExerciseTeamUser> captured = teamUserListCaptor.getValue();
    assertEquals(2, captured.size());
    captured.forEach(etu -> assertEquals(targetExercise, etu.getExercise()));
    assertEquals(user1, captured.get(0).getUser());
    assertEquals(user2, captured.get(1).getUser());
  }

  @Test
  void given_excludedUser_should_notEnableThemOnTheSimulation() {
    // -- ARRANGE --
    Exercise simulation = createDefaultCrisisExercise();
    simulation.setTenant(new Tenant(SIMULATION_TENANT_ID));
    Team team = getDefaultTeam();
    User kept = getUser("Kept", "User", "kept@test.invalid");
    kept.setId("user-kept");
    User denied = getUser("Denied", "User", "denied@test.invalid");
    denied.setId("user-denied");
    team.setUsers(new ArrayList<>(List.of(kept, denied)));

    when(exerciseRepository.findById("sim-1")).thenReturn(Optional.of(simulation));
    when(teamRepository.findById("team-1")).thenReturn(Optional.of(team));
    when(tenantUserService.findMembers(eq(SIMULATION_TENANT_ID), anyList()))
        .thenReturn(List.of(kept, denied));

    // -- ACT --
    exerciseTeamUserService.enableTargetedTeamMembers(
        "sim-1", List.of("team-1"), Set.of("user-denied"));

    // -- ASSERT: only the kept member gains an exercise_teams_users link; the denied user never
    // does. Enablement now goes through the DB-atomic idempotent insert (ON CONFLICT DO NOTHING)
    // instead of a check-then-save, so the link is verified by the insertIfAbsent call.
    verify(exerciseTeamUserRepository).insertIfAbsent("sim-1", "team-1", "user-kept");
    verify(exerciseTeamUserRepository, never()).insertIfAbsent("sim-1", "team-1", "user-denied");
  }

  @Test
  void given_teamMemberOutsideSimulationTenant_should_notEnableThemOnTheSimulation() {
    // -- ARRANGE --
    Exercise simulation = createDefaultCrisisExercise();
    simulation.setTenant(new Tenant(SIMULATION_TENANT_ID));
    Team team = getDefaultTeam();
    User member = getUser("Member", "User", "member@test.invalid");
    member.setId("user-member");
    User outsider = getUser("Outsider", "User", "outsider@test.invalid");
    outsider.setId("user-outsider");
    team.setUsers(new ArrayList<>(List.of(member, outsider)));

    when(exerciseRepository.findById("sim-1")).thenReturn(Optional.of(simulation));
    when(teamRepository.findById("team-1")).thenReturn(Optional.of(team));
    when(tenantUserService.findMembers(eq(SIMULATION_TENANT_ID), anyList()))
        .thenReturn(List.of(member));

    // -- ACT --
    exerciseTeamUserService.enableTargetedTeamMembers("sim-1", List.of("team-1"), Set.of());

    // -- ASSERT --
    verify(exerciseTeamUserRepository).insertIfAbsent("sim-1", "team-1", "user-member");
    verify(exerciseTeamUserRepository, never()).insertIfAbsent("sim-1", "team-1", "user-outsider");
  }
}
