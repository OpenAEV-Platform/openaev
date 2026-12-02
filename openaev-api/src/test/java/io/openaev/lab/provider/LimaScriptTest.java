package io.openaev.lab.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Lima script")
class LimaScriptTest {

  @Test
  @DisplayName("A Windows host runs the PowerShell script, with the operation and its arguments")
  void given_aWindowsHost_should_runThePowerShellScript() {
    // Act
    List<String> command = new LimaScript(true).command("start", "lab-a1-1");

    // Assert
    assertThat(command.subList(0, 6))
        .containsExactly(
            "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", command.get(5));
    assertThat(command.get(5)).endsWith("lima-vm.ps1");
    assertThat(command.subList(6, command.size())).containsExactly("start", "lab-a1-1");
    assertThat(Path.of(command.get(5))).exists();
  }

  @Test
  @DisplayName("Any other host runs the shell script")
  void given_aUnixHost_should_runTheShellScript() throws Exception {
    // Act
    List<String> command = new LimaScript(false).command("list");

    // Assert
    assertThat(command.getFirst()).isEqualTo("sh");
    assertThat(command.get(1)).endsWith("lima-vm.sh");
    assertThat(command.subList(2, command.size())).containsExactly("list");
    assertThat(Files.readString(Path.of(command.get(1)))).contains("limactl start");
  }
}
