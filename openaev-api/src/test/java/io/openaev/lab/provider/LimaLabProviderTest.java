package io.openaev.lab.provider;

import static io.openaev.lab.provider.LimaLabProvider.AVAILABILITY_TIMEOUT;
import static io.openaev.lab.provider.LimaLabProvider.CREATE_TIMEOUT;
import static io.openaev.lab.provider.LimaLabProvider.NOT_INSTALLED;
import static io.openaev.lab.provider.LimaLabProvider.RUN_TIMEOUT;
import static io.openaev.lab.provider.LimaLabProvider.TEMPLATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("Lima lab provider")
class LimaLabProviderTest {

  private static final CommandRunner.Result OK = new CommandRunner.Result(0, "");
  private static final List<String> SHELL =
      List.of("limactl", "shell", "--workdir", "/", "lab-a1-1", "sudo", "sh");

  @Mock private CommandRunner commandRunner;
  @InjectMocks private LimaLabProvider provider;

  private static List<String> startCommand(String name) {
    return List.of(
        "limactl",
        "start",
        "--name=" + name,
        "--cpus=2",
        "--memory=2",
        "--disk=20",
        "--tty=false",
        TEMPLATE);
  }

  @Nested
  @DisplayName("Create")
  class Create {

    @Test
    @DisplayName("Starts each VM from the cloud image, then names its host after it")
    void given_twoNames_should_startEachVmAndSetItsHostname() {
      // Arrange
      when(commandRunner.run(any(), any(), any())).thenReturn(OK);

      // Act
      provider.create(List.of("lab-a1-1", "lab-a1-2"));

      // Assert
      for (String name : List.of("lab-a1-1", "lab-a1-2")) {
        verify(commandRunner).run(startCommand(name), "", CREATE_TIMEOUT);
        verify(commandRunner)
            .run(
                eq(List.of("limactl", "shell", "--workdir", "/", name, "sudo", "sh")),
                contains("hostnamectl set-hostname " + name),
                eq(RUN_TIMEOUT));
      }
    }

    @Test
    @DisplayName("A VM that fails to start is named in the error, the others are still created")
    void given_oneVmFailing_should_createTheOthersAndNameTheFailedOne() {
      // Arrange
      when(commandRunner.run(any(), any(), any())).thenReturn(OK);
      when(commandRunner.run(startCommand("lab-a1-2"), "", CREATE_TIMEOUT))
          .thenReturn(new CommandRunner.Result(1, "FATA[0001] disk full"));

      // Act & Assert
      assertThatThrownBy(() -> provider.create(List.of("lab-a1-1", "lab-a1-2")))
          .isInstanceOf(LabProviderException.class)
          .hasMessageContaining("lab-a1-2")
          .hasMessageContaining("disk full")
          .hasMessageNotContaining("lab-a1-1");
      verify(commandRunner).run(startCommand("lab-a1-1"), "", CREATE_TIMEOUT);
    }
  }

  @Nested
  @DisplayName("Install agent")
  class InstallAgent {

    @Test
    @DisplayName("Runs the installer as root in the VM")
    void given_anInstaller_should_runItAsRootInTheVm() {
      // Arrange
      when(commandRunner.run(SHELL, "installer", RUN_TIMEOUT)).thenReturn(OK);

      // Act
      provider.installAgent("lab-a1-1", "installer");

      // Assert
      verify(commandRunner).run(SHELL, "installer", RUN_TIMEOUT);
    }

    @Test
    @DisplayName("An installer that fails throws, with the end of its output")
    void given_aFailingInstaller_should_throwWithItsOutput() {
      // Arrange
      when(commandRunner.run(SHELL, "installer", RUN_TIMEOUT))
          .thenReturn(new CommandRunner.Result(7, "installer: cannot reach the platform"));

      // Act & Assert
      assertThatThrownBy(() -> provider.installAgent("lab-a1-1", "installer"))
          .isInstanceOf(LabProviderException.class)
          .hasMessageContaining("install the agent in lab-a1-1")
          .hasMessageContaining("exit code 7")
          .hasMessageContaining("cannot reach the platform");
    }
  }

  @Test
  @DisplayName("List keeps the VMs with the prefix, not Lima's warning when there is none")
  void given_vmsAndAWarning_should_listOnlyTheNamesWithThePrefix() {
    // Arrange
    when(commandRunner.run(any(), eq(""), any()))
        .thenReturn(
            new CommandRunner.Result(
                0, "lab-a1-1\nvm1\nlab-b2-1\nlevel=warning msg=\"No instance found\"\n"));

    // Act
    List<String> vms = provider.list("lab-");

    // Assert
    assertThat(vms).containsExactly("lab-a1-1", "lab-b2-1");
  }

  @Nested
  @DisplayName("Availability")
  class Availability {

    private static final List<String> VERSION = List.of("limactl", "--version");

    @Test
    @DisplayName("Lima found: available, and not checked again")
    void given_limaInstalled_should_beAvailableAndCached() {
      // Arrange
      when(commandRunner.run(VERSION, "", AVAILABILITY_TIMEOUT))
          .thenReturn(new CommandRunner.Result(0, "limactl version 2.3.0"));

      // Act
      provider.unavailableReason();

      // Assert
      assertThat(provider.unavailableReason()).isEmpty();
      verify(commandRunner, times(1)).run(VERSION, "", AVAILABILITY_TIMEOUT);
    }

    @Test
    @DisplayName("Lima missing: says how to install it")
    void given_noLima_should_explainHowToInstallIt() {
      // Arrange
      when(commandRunner.run(VERSION, "", AVAILABILITY_TIMEOUT))
          .thenThrow(new LabProviderException("Cannot run limactl"));

      // Act & Assert
      assertThat(provider.unavailableReason()).contains(NOT_INSTALLED);
    }
  }

  @ParameterizedTest(name = "refuses \"{0}\"")
  @ValueSource(strings = {"", "lab a", "lab;reboot", "Lab-1", "lab-", "$(id)"})
  @DisplayName("A name a shell would interpret never reaches Lima")
  void given_anUnsafeName_should_refuseItBeforeRunningAnything(String name) {
    // Act & Assert
    assertThatThrownBy(() -> provider.delete(name)).isInstanceOf(IllegalArgumentException.class);
    verify(commandRunner, never()).run(any(), any(), any());
  }
}
