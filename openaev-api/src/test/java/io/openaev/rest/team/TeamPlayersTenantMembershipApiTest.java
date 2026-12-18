package io.openaev.rest.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;

import io.openaev.utils.mockUser.WithMockUser;
import java.util.UUID;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.annotation.Transactional;

/**
 * A team, a simulation or a scenario takes the players who are members of its tenant: a user who is
 * a member of another tenant only is not linked, on the route that sets the players of a team and
 * on the routes that add or enable players of a simulation or a scenario. Such an id is ignored as
 * an unknown one, and the members of the request are linked. The links are read back from the rows,
 * never from the status alone. The caller is an administrator whose only tenant is A.
 */
@TestInstance(PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Players of a team, a simulation or a scenario are members of its tenant")
class TeamPlayersTenantMembershipApiTest extends TeamPlayersTestHelper {

  @Nested
  @DisplayName("Set the players of a team")
  class SetTeamPlayers {

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The players of a team do not include a user who is not a member of its tenant")
    void given_userOfOtherTenant_should_notBeLinkedToTeam(Route route) throws Exception {
      // Arrange
      leaveTheTestTransaction();
      Answer unknown = setTeamPlayers(route, UUID.randomUUID().toString());

      // Act
      Answer answer = setTeamPlayers(route, memberOfB);

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly
          .assertThat(answer.status())
          .as("status, as for an unknown id")
          .isEqualTo(unknown.status());
      softly
          .assertThat(teamRows(tenantA, teamId, memberOfB))
          .as("link row of the user of tenant B to the team of tenant A")
          .isZero();
      softly.assertAll();
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The players of a team are linked for the members of its tenant only")
    void given_memberAndUserOfOtherTenant_should_linkOnlyTheMemberToTeam(Route route)
        throws Exception {
      // Arrange
      leaveTheTestTransaction();

      // Act
      Answer answer = setTeamPlayers(route, memberOfA, memberOfB);

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status").isBetween(200, 299);
      softly
          .assertThat(teamRows(tenantA, teamId, memberOfB))
          .as("link row of the user of tenant B to the team of tenant A")
          .isZero();
      softly
          .assertThat(teamRows(tenantA, teamId, memberOfA))
          .as("link row of the member of tenant A to the team of tenant A")
          .isEqualTo(1);
      softly.assertAll();
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName(
        "The players of a team drop a player who has left its tenant, even when sent again")
    void given_playerWhoLeftTheTenant_should_beDroppedWhenTheTeamIsUpdated(Route route)
        throws Exception {
      // Arrange: a player of the team, active in a simulation team, not a member of A.
      String leaver = playerOf(tenantB);
      link(Target.SIMULATION, tenantA, teamId, leaver);
      leaveTheTestTransaction();
      assertThat(teamRows(tenantA, teamId, leaver))
          .as("the player is linked to the team before the update")
          .isEqualTo(1);

      // Act: the id of the player who left is sent again, next to a member of A.
      Answer answer = setTeamPlayers(route, memberOfA, leaver);

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status").isBetween(200, 299);
      softly
          .assertThat(teamRows(tenantA, teamId, leaver))
          .as("link row of the player who is not a member of tenant A to the team")
          .isZero();
      softly
          .assertThat(activeRows(Target.SIMULATION, null, leaver))
          .as("link row of the player who is not a member of tenant A to the simulation team")
          .isZero();
      softly
          .assertThat(teamRows(tenantA, teamId, memberOfA))
          .as("link row of the member of tenant A to the team")
          .isEqualTo(1);
      softly.assertAll();
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    @DisplayName("The players of a team include a member of its tenant")
    void given_memberOfTenant_should_beLinkedToTeam(Route route) throws Exception {
      // Arrange
      leaveTheTestTransaction();

      // Act
      Answer answer = setTeamPlayers(route, memberOfA);

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status").isBetween(200, 299);
      softly
          .assertThat(teamRows(tenantA, teamId, memberOfA))
          .as("link row of the member of tenant A to the team of tenant A")
          .isEqualTo(1);
      softly.assertAll();
    }
  }

  @Nested
  @DisplayName("Add the players of a team to a simulation or a scenario")
  class AddPlayers {

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @DisplayName("A simulation or a scenario does not add a user who is not a member of its tenant")
    void given_userOfOtherTenant_should_notBeAdded(Target target, Route route) throws Exception {
      // Arrange
      leaveTheTestTransaction();
      Answer unknown = add(target, route, teamId, UUID.randomUUID().toString());

      // Act
      Answer answer = add(target, route, teamId, memberOfB);

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly
          .assertThat(answer.status())
          .as("status, as for an unknown id")
          .isEqualTo(unknown.status());
      softly
          .assertThat(teamRows(tenantA, teamId, memberOfB))
          .as("link row of the user of tenant B to the team of tenant A")
          .isZero();
      softly
          .assertThat(activeRows(target, null, memberOfB))
          .as("link row of the user of tenant B to the %s of tenant A", target)
          .isZero();
      softly.assertAll();
    }

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @DisplayName("A simulation or a scenario adds a member of its tenant")
    void given_memberOfTenant_should_beAdded(Target target, Route route) throws Exception {
      // Arrange
      leaveTheTestTransaction();

      // Act
      Answer answer = add(target, route, teamId, memberOfA);

      // Assert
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
  @DisplayName("Enable the players of a team on a simulation or a scenario")
  class EnablePlayers {

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @DisplayName(
        "A simulation or a scenario does not enable a user who is not a member of its tenant")
    void given_userOfOtherTenant_should_notBeEnabled(Target target, Route route) throws Exception {
      // Arrange
      leaveTheTestTransaction();
      Answer unknown = enable(target, route, teamId, UUID.randomUUID().toString());

      // Act
      Answer answer = enable(target, route, teamId, memberOfB);

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status").isBetween(200, 299);
      softly
          .assertThat(answer.status())
          .as("status, as for an unknown id")
          .isEqualTo(unknown.status());
      softly
          .assertThat(activeRows(target, null, memberOfB))
          .as("link row of the user of tenant B to the %s of tenant A", target)
          .isZero();
      softly.assertAll();
    }

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @DisplayName("A simulation or a scenario enables the members of its tenant only")
    void given_memberAndUserOfOtherTenant_should_enableOnlyTheMember(Target target, Route route)
        throws Exception {
      // Arrange
      leaveTheTestTransaction();

      // Act
      Answer answer = enable(target, route, teamId, memberOfA, memberOfB);

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status").isBetween(200, 299);
      softly
          .assertThat(activeRows(target, null, memberOfB))
          .as("link row of the user of tenant B to the %s of tenant A", target)
          .isZero();
      softly
          .assertThat(activeRows(target, null, memberOfA))
          .as("link row of the member of tenant A to the %s of tenant A", target)
          .isEqualTo(1);
      softly.assertAll();
    }

    @ParameterizedTest
    @CsvSource(textBlock = TARGETS_AND_ROUTES)
    @DisplayName("A simulation or a scenario enables a member of its tenant")
    void given_memberOfTenant_should_beEnabled(Target target, Route route) throws Exception {
      // Arrange
      leaveTheTestTransaction();

      // Act
      Answer answer = enable(target, route, teamId, memberOfA);

      // Assert
      SoftAssertions softly = new SoftAssertions();
      softly.assertThat(answer.status()).as("status").isBetween(200, 299);
      softly
          .assertThat(activeRows(target, null, memberOfA))
          .as("link row of the member of tenant A to the %s of tenant A", target)
          .isEqualTo(1);
      softly.assertAll();
    }
  }
}
