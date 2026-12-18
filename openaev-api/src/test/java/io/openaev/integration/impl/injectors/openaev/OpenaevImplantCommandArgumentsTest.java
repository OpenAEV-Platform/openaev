package io.openaev.integration.impl.injectors.openaev;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("OpenaevImplantCommandBuilder arguments tests")
class OpenaevImplantCommandArgumentsTest {

  @Test
  @DisplayName("Should pass the inject authorisation code to the implant in every command")
  void given_executorCommands_should_passAuthorisationToImplant() {
    // Act
    var commands = OpenaevImplantCommandBuilder.buildExecutorCommands(3600);

    // Assert
    assertThat(commands)
        .isNotEmpty()
        .allSatisfy(
            (key, command) ->
                assertThat(command)
                    .as(key)
                    .contains(
                        "--inject-id #{inject} --inject-authorisation #{injectAuthorisation} --tenant-id"));
  }
}
