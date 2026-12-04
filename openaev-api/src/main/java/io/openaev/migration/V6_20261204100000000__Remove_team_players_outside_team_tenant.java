package io.openaev.migration;

import java.sql.Statement;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Makes every player of a team a member of the team's tenant, or removes them from the team and
 * from its simulation and scenario audiences.
 *
 * <p>A player is a member of the tenant of each team they play in. Two writers broke this rule:
 *
 * <ul>
 *   <li>imports created their users with no tenant at all and put them in the imported teams: a
 *       player who is a member of no tenant becomes a member of the tenant of each team they play
 *       in, as the import does now;
 *   <li>a user detached from a tenant stayed in its teams, so its injects still reached them. A
 *       player who is a member of other tenants only is removed from the team's tenant: nothing
 *       tells them apart from a user an import reused from another tenant, and an administrator of
 *       the tenant can add them back, which makes them a member.
 * </ul>
 *
 * <p>The memberships go first, then the audiences, then the team memberships. Only counts are
 * logged. The team search documents do not hold the players, so no re-feed is needed.
 */
@Slf4j
@Component
public class V6_20261204100000000__Remove_team_players_outside_team_tenant
    extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      int attached =
          statement.executeUpdate(
              """
              INSERT INTO users_tenants (user_id, tenant_id)
              SELECT DISTINCT ut_team.user_id, t.tenant_id
              FROM users_teams ut_team
              JOIN teams t ON t.team_id = ut_team.team_id
              WHERE NOT EXISTS (SELECT 1 FROM users_tenants ut
                                WHERE ut.user_id = ut_team.user_id)
              ON CONFLICT DO NOTHING;
              """);
      log.info("Made {} team players of no tenant members of their team's tenant", attached);
      for (String table : new String[] {"exercises_teams_users", "scenarios_teams_users"}) {
        int removed =
            statement.executeUpdate(
                """
                DELETE FROM %s audience
                USING teams t
                WHERE t.team_id = audience.team_id
                  AND NOT EXISTS (SELECT 1 FROM users_tenants ut
                                  WHERE ut.user_id = audience.user_id
                                    AND ut.tenant_id = t.tenant_id);
                """
                    .formatted(table));
        log.info("Removed {} {} rows of players outside the team's tenant", removed, table);
      }
      int removed =
          statement.executeUpdate(
              """
              DELETE FROM users_teams ut_team
              USING teams t
              WHERE t.team_id = ut_team.team_id
                AND NOT EXISTS (SELECT 1 FROM users_tenants ut
                                WHERE ut.user_id = ut_team.user_id
                                  AND ut.tenant_id = t.tenant_id);
              """);
      log.info("Removed {} users_teams rows of players outside the team's tenant", removed);
    }
  }
}
