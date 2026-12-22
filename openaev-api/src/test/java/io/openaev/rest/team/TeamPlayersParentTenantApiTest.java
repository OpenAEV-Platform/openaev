package io.openaev.rest.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.database.model.Capability;
import io.openaev.utils.fixtures.PlatformRoleFixture;
import io.openaev.utils.fixtures.composers.PlatformRoleComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupComposer;
import io.openaev.utils.fixtures.platform.PlatformGroupFixture;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * On the simulation and scenario player routes, the tenant is the one of the simulation or the
 * scenario, also for a caller who works in tenants A and B: a team of B is refused like an unknown
 * team, and nothing is linked or removed through it. The links are read back from the rows, never
 * from the status.
 */
@TestInstance(PER_CLASS)
@Transactional
@DisplayName("The team players of a simulation or a scenario follow the tenant of their parent")
class TeamPlayersParentTenantApiTest extends TeamPlayersTestHelper {

  @Autowired private PlatformGroupComposer platformGroupComposer;
  @Autowired private PlatformRoleComposer platformRoleComposer;

  @BeforeEach
  void resetComposers() {
    platformGroupComposer.reset();
    platformRoleComposer.reset();
  }

  @Nested
  @WithMockUser(isAdmin = true)
  @DisplayName("Add or enable through a team, by an administrator who works in A and B")
  class AddOrEnable {

    @ParameterizedTest
    @EnumSource(Target.class)
    @DisplayName("A simulation or a scenario adds the players of a team of its own tenant only")
    void given_teamOfOtherTenant_should_notBeUsedToAdd(Target target) throws Exception {
      // Arrange
      String teamOfB = teamOfBWithCallerInBothTenants();
      Answer unknown = add(target, Route.CALLER_TENANT, UUID.randomUUID().toString(), memberOfB);

      // Act
      Answer ofB = add(target, Route.CALLER_TENANT, teamOfB, memberOfB);
      Answer ofA = add(target, Route.CALLER_TENANT, teamOfB, memberOfA);

      // Assert
      SoftAssertions softly = refusedLikeAnUnknownTeam(target, teamOfB, unknown, ofB, ofA);
      softly
          .assertThat(teamRows(tenantB, teamOfB, memberOfB))
          .as("team link row of the user of tenant B to the team of tenant B")
          .isZero();
      softly
          .assertThat(teamRows(tenantB, teamOfB, memberOfA))
          .as("team link row of the member of tenant A to the team of tenant B")
          .isZero();
      softly.assertAll();
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    @DisplayName("A simulation or a scenario enables the players of a team of its own tenant only")
    void given_teamOfOtherTenant_should_notBeUsedToEnable(Target target) throws Exception {
      // Arrange
      String teamOfB = teamOfBWithCallerInBothTenants();
      Answer unknown = enable(target, Route.CALLER_TENANT, UUID.randomUUID().toString(), memberOfB);

      // Act
      Answer ofB = enable(target, Route.CALLER_TENANT, teamOfB, memberOfB);
      Answer ofA = enable(target, Route.CALLER_TENANT, teamOfB, memberOfA);

      // Assert
      refusedLikeAnUnknownTeam(target, teamOfB, unknown, ofB, ofA).assertAll();
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    @DisplayName("A simulation or a scenario adds the member of its tenant to a team of its tenant")
    void given_callerInBothTenants_should_addMemberToTeamOfItsTenant(Target target)
        throws Exception {
      // Arrange
      callerWorksInBothTenants();
      leaveTheTestTransaction();

      // Act
      Answer answer = add(target, Route.CALLER_TENANT, teamId, memberOfA);

      // Assert
      assertLinkedToItsTenantTeam(target, answer);
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    @DisplayName(
        "A simulation or a scenario enables the member of its tenant on a team of its tenant")
    void given_callerInBothTenants_should_enableMemberOnTeamOfItsTenant(Target target)
        throws Exception {
      // Arrange
      callerWorksInBothTenants();
      leaveTheTestTransaction();

      // Act
      Answer answer = enable(target, Route.CALLER_TENANT, teamId, memberOfA);

      // Assert
      assertLinkedToItsTenantTeam(target, answer);
    }

    private SoftAssertions refusedLikeAnUnknownTeam(
        Target target, String teamOfB, Answer unknown, Answer ofB, Answer ofA) {
      SoftAssertions softly = new SoftAssertions();
      softly
          .assertThat(ofB.status())
          .as("status, as for an unknown team")
          .isEqualTo(unknown.status());
      softly
          .assertThat(ofA.status())
          .as("status, as for an unknown team")
          .isEqualTo(unknown.status());
      softly
          .assertThat(activeRows(target, null, memberOfB))
          .as("link row of the user of tenant B to the %s of tenant A", target)
          .isZero();
      softly
          .assertThat(activeRows(target, null, memberOfA))
          .as("link row of the member of tenant A through the team of tenant B")
          .isZero();
      return softly;
    }

    private void assertLinkedToItsTenantTeam(Target target, Answer answer) {
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status").isBetween(200, 299);
      softly
          .assertThat(activeRows(target, null, memberOfA))
          .as("link row of the member of tenant A to the %s of tenant A", target)
          .isEqualTo(1);
      softly.assertAll();
    }
  }

  @Nested
  @DisplayName("Remove the players of a team, by a caller who works in A and B")
  class Remove {

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @WithMockUser(isAdmin = true)
    @DisplayName("An administrator removes the players of a team of the tenant of the target only")
    void given_administratorAndTeamOfOtherTenant_should_notRemovePlayers(Target target, Route route)
        throws Exception {
      // Arrange
      callerWorksInBothTenants();
      String teamOfB = teamOfBWithLinkedPlayer(target);
      Answer unknown = remove(target, route, UUID.randomUUID().toString(), memberOfB);

      // Act
      Answer answer = remove(target, route, teamOfB, memberOfB);

      // Assert
      assertRemoveOfTeamOfOtherTenantRefused(target, teamOfB, answer, unknown, 404);
    }

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @WithMockUser
    @DisplayName(
        "A tenant bypass holder removes nothing of a team of another tenant, as its scope decides")
    void given_tenantBypassAndTeamOfOtherTenant_should_notRemovePlayers(Target target, Route route)
        throws Exception {
      // Arrange
      callerHoldsTenantBypassInA();
      // The bypass of A applies where the request names A: with two tenants in scope it names none.
      int expected = route == Route.TENANT_PREFIXED ? 404 : 403;
      String teamOfB = teamOfBWithLinkedPlayer(target);
      Answer unknown = remove(target, route, UUID.randomUUID().toString(), memberOfB);

      // Act
      Answer answer = remove(target, route, teamOfB, memberOfB);

      // Assert
      assertRemoveOfTeamOfOtherTenantRefused(target, teamOfB, answer, unknown, expected);
    }

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @WithMockUser
    @DisplayName(
        "A platform bypass holder who is not an administrator is refused on a team of another"
            + " tenant")
    void given_platformBypassAndTeamOfOtherTenant_should_notRemovePlayers(
        Target target, Route route) throws Exception {
      // Arrange
      callerHoldsPlatformBypass();
      String teamOfB = teamOfBWithLinkedPlayer(target);
      Answer unknown = remove(target, route, UUID.randomUUID().toString(), memberOfB);

      // Act
      Answer answer = remove(target, route, teamOfB, memberOfB);

      // Assert
      assertRemoveOfTeamOfOtherTenantRefused(target, teamOfB, answer, unknown, 403);
    }

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @WithMockUser(isAdmin = true)
    @DisplayName("An administrator removes the players of a team of the tenant of the target")
    void given_administratorAndTeamOfItsTenant_should_removePlayers(Target target, Route route)
        throws Exception {
      // Arrange
      callerWorksInBothTenants();
      linkPlayerOfAToTeamOfA(target);

      // Act
      Answer answer = remove(target, route, teamId, memberOfA);

      // Assert
      assertRemoveOfTeamOfItsTenant(target, answer, true);
    }

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @WithMockUser
    @DisplayName("A tenant bypass holder removes the players of a team of the target's tenant")
    void given_tenantBypassAndTeamOfItsTenant_should_removePlayersWhereItsScopeNamesTheTenant(
        Target target, Route route) throws Exception {
      // Arrange
      callerHoldsTenantBypassInA();
      linkPlayerOfAToTeamOfA(target);

      // Act
      Answer answer = remove(target, route, teamId, memberOfA);

      // Assert
      assertRemoveOfTeamOfItsTenant(target, answer, route == Route.TENANT_PREFIXED);
    }

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @WithMockUser
    @DisplayName(
        "A platform bypass holder who is not an administrator is refused on a team of the target's"
            + " tenant")
    void given_platformBypassAndTeamOfItsTenant_should_beRefused(Target target, Route route)
        throws Exception {
      // Arrange
      callerHoldsPlatformBypass();
      linkPlayerOfAToTeamOfA(target);

      // Act
      Answer answer = remove(target, route, teamId, memberOfA);

      // Assert
      assertRemoveOfTeamOfItsTenant(target, answer, false);
    }

    /** A team of B, linked to its player on the target, the test transaction left. */
    private String teamOfBWithLinkedPlayer(Target target) {
      String teamOfB = teamOfTenantB();
      link(target, tenantB, teamOfB, memberOfB);
      leaveTheTestTransaction();
      assertFixturesOfBothTenants(teamOfB);
      assertThat(teamRows(tenantB, teamOfB, memberOfB))
          .as("team link row of the user of tenant B before the request")
          .isEqualTo(1);
      return teamOfB;
    }

    /**
     * The team is B's: nothing is removed, and the answer is the one of an unknown team, which is
     * the expected one: 404 where the caller reaches the target, 403 where the access check refuses
     * first.
     */
    private void assertRemoveOfTeamOfOtherTenantRefused(
        Target target, String teamOfB, Answer answer, Answer unknown, int expectedStatus) {
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status").isEqualTo(expectedStatus);
      softly
          .assertThat(answer.status())
          .as("status, as for an unknown team")
          .isEqualTo(unknown.status());
      softly
          .assertThat(teamRows(tenantB, teamOfB, memberOfB))
          .as("team link row of the user of tenant B to the team of tenant B")
          .isEqualTo(1);
      softly
          .assertThat(activeRows(target, teamOfB, memberOfB))
          .as("link row of the user of tenant B to the target through the team of tenant B")
          .isEqualTo(1);
      softly.assertAll();
    }

    /** The team of A, linked to its player on the target, the test transaction left. */
    private void linkPlayerOfAToTeamOfA(Target target) {
      link(target, tenantA, teamId, memberOfA);
      leaveTheTestTransaction();
    }

    /**
     * Control: the team is A's, like the target. The player is removed where the caller may write
     * the target; where the access check refuses, the answer is 403 and the rows are as they were.
     */
    private void assertRemoveOfTeamOfItsTenant(Target target, Answer answer, boolean mayWrite) {
      SoftAssertions softly = new SoftAssertions();
      if (mayWrite) {
        softly.assertThat(answer.status()).as("status").isBetween(200, 299);
      } else {
        softly.assertThat(answer.status()).as("status").isEqualTo(403);
      }
      int expectedRows = mayWrite ? 0 : 1;
      softly
          .assertThat(teamRows(tenantA, teamId, memberOfA))
          .as("team link row of the member of tenant A to the team of tenant A")
          .isEqualTo(expectedRows);
      softly
          .assertThat(activeRows(target, teamId, memberOfA))
          .as("link row of the member of tenant A to the target")
          .isEqualTo(expectedRows);
      softly.assertAll();
    }
  }

  // -- CALLERS AND FIXTURES --

  /** The caller also works in tenant B, so the request scope spans A and B. */
  private void callerWorksInBothTenants() {
    tenantIsolationHelper.attachCurrentUserToTenant(tenantB);
  }

  /** The caller also works in B, and holds BYPASS in A only. */
  private void callerHoldsTenantBypassInA() {
    callerWorksInBothTenants();
    tenantIsolationHelper.grantCapabilitiesInTenant(tenantA, Set.of(Capability.BYPASS));
  }

  private void callerHoldsPlatformBypass() {
    callerWorksInBothTenants();
    var group = PlatformGroupFixture.getPlatformGroup("remove-" + UUID.randomUUID());
    group.setUsers(List.of(testUserHolder.get()));
    platformGroupComposer
        .forPlatformGroup(group)
        .withRole(
            platformRoleComposer.forPlatformRole(
                PlatformRoleFixture.getPlatformRole(
                    "remove-" + UUID.randomUUID(), Set.of(Capability.BYPASS))))
        .persist();
    entityManager.flush();
    entityManager.clear();
  }

  /** A team of B, the caller working in A and B, the test transaction left. */
  private String teamOfBWithCallerInBothTenants() {
    callerWorksInBothTenants();
    String teamOfB = teamOfTenantB();
    leaveTheTestTransaction();
    assertFixturesOfBothTenants(teamOfB);
    return teamOfB;
  }

  /** The rows the rule is about exist: the team is tenant B's, and its player belongs to B only. */
  private void assertFixturesOfBothTenants(String teamOfB) {
    assertThat(tenantOfTeam(tenantB, teamOfB)).as("tenant of the team").isEqualTo(tenantB);
    assertThat(isMember(memberOfB, tenantB))
        .as("membership of the user of tenant B in tenant B")
        .isTrue();
    assertThat(isMember(memberOfB, tenantA))
        .as("membership of the user of tenant B in tenant A")
        .isFalse();
  }
}
