package io.openaev.rest.finding;

import io.openaev.database.model.Filters.Filter;
import io.openaev.database.model.Filters.FilterMode;
import io.openaev.database.model.Filters.FilterOperator;
import io.openaev.service.TeamService;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Rewrites a {@code finding_teams} filter of a findings search into a {@code finding_user} filter
 * on the members of the requested teams.
 *
 * <p>{@code finding_teams} is declared on the path {@code location.user.teams.id}, which the JPA
 * filter joins and tests row by row: for a player in teams A and B, {@code not_eq [A]} matched
 * through B, and {@code eq} on A and B could never match. A finding has one user, so a filter on
 * {@code finding_user} keeps the meaning of the filter mode. Other operators ({@code empty}, {@code
 * not_empty}) keep the path.
 */
@Component
@RequiredArgsConstructor
public class FindingTeamFilterResolver extends FindingMembershipFilterResolver {

  static final String TEAMS_KEY = "finding_teams";
  static final String USER_KEY = "finding_user";

  /** Matches no user: a team with no member must filter every finding out, not none. */
  static final String NO_MEMBER = "__no_team_member__";

  private final TeamService teamService;

  @Override
  protected String key() {
    return TEAMS_KEY;
  }

  @Override
  protected Set<FilterOperator> operators() {
    return Set.of(
        FilterOperator.eq,
        FilterOperator.contains,
        FilterOperator.not_eq,
        FilterOperator.not_contains);
  }

  /**
   * "None of these teams" excludes the members of any of them, "every one of these teams" (mode
   * and) keeps the users in all of them, "any of these teams" the users in at least one.
   */
  @Override
  protected List<Filter> rewrite(final Filter filter, final FilterMode groupMode) {
    List<String> teamIds =
        filter.getValues().stream().filter(id -> id != null && !id.isBlank()).toList();
    if (teamIds.isEmpty()) {
      return List.of(filter);
    }
    Map<String, Set<String>> membersByTeam = this.teamService.memberUserIdsByTeam(teamIds);
    boolean negative =
        filter.getOperator() == FilterOperator.not_eq
            || filter.getOperator() == FilterOperator.not_contains;
    Set<String> userIds =
        !negative && filter.getMode() == FilterMode.and
            ? membersOfAll(teamIds, membersByTeam)
            : membersOfAny(teamIds, membersByTeam);
    return List.of(
        membersFilter(
            filter,
            USER_KEY,
            negative ? FilterOperator.not_eq : FilterOperator.eq,
            userIds,
            NO_MEMBER));
  }

  private static Set<String> membersOfAny(
      final List<String> teamIds, final Map<String, Set<String>> membersByTeam) {
    Set<String> userIds = new LinkedHashSet<>();
    teamIds.forEach(teamId -> userIds.addAll(membersByTeam.getOrDefault(teamId, Set.of())));
    return userIds;
  }

  private static Set<String> membersOfAll(
      final List<String> teamIds, final Map<String, Set<String>> membersByTeam) {
    Set<String> userIds = new HashSet<>(membersByTeam.getOrDefault(teamIds.getFirst(), Set.of()));
    teamIds.forEach(teamId -> userIds.retainAll(membersByTeam.getOrDefault(teamId, Set.of())));
    return userIds;
  }
}
