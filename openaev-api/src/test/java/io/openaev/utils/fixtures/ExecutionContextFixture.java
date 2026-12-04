package io.openaev.utils.fixtures;

import io.openaev.database.model.Team;
import io.openaev.database.model.User;
import io.openaev.execution.ExecutionContext;
import java.util.List;

public class ExecutionContextFixture {

  private ExecutionContextFixture() {}

  /** One recipient per member of each team, as the execution resolves the players of its teams. */
  public static List<ExecutionContext> recipientsOf(List<Team> teams) {
    return teams.stream()
        .flatMap(team -> team.getUsers().stream().map(user -> recipientOf(user, team)))
        .toList();
  }

  public static ExecutionContext recipientOf(User user, Team team) {
    return new ExecutionContext(user, List.of(team.getName()));
  }
}
