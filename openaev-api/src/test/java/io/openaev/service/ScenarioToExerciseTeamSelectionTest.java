package io.openaev.service;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.openaev.database.model.Team;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Teams to evaluate: scenario to simulation translation")
class ScenarioToExerciseTeamSelectionTest {

  private final ObjectMapper mapper = new ObjectMapper();

  private static Team team(String id) {
    Team team = new Team();
    team.setId(id);
    return team;
  }

  @Test
  @DisplayName("A contextual team is replaced by its copy, other teams are kept")
  void translatesContextualTeams() throws Exception {
    ObjectNode content =
        (ObjectNode)
            mapper.readTree(
                """
                {"expectations":[{"expectation_name":"a","expectation_team_ids":["ctx","global"]},
                                 {"expectation_name":"b"}]}
                """);

    ObjectNode result =
        ScenarioToExerciseService.translateExpectationTeamIds(
            content, Map.of("ctx", team("copy")));

    assertEquals(
        "[\"copy\",\"global\"]", result.get("expectations").get(0).get("expectation_team_ids").toString());
    assertFalse(result.get("expectations").get(1).has("expectation_team_ids"));
    // the scenario content is left untouched
    assertEquals(
        "[\"ctx\",\"global\"]", content.get("expectations").get(0).get("expectation_team_ids").toString());
  }

  @Test
  @DisplayName("Content without expectations or without contextual team is returned as is")
  void leavesOtherContentUntouched() throws Exception {
    ObjectNode content = (ObjectNode) mapper.readTree("{\"subject\":\"s\"}");
    assertSame(
        content,
        ScenarioToExerciseService.translateExpectationTeamIds(content, Map.of("a", team("b"))));
    assertNull(ScenarioToExerciseService.translateExpectationTeamIds(null, Map.of()));
  }
}
