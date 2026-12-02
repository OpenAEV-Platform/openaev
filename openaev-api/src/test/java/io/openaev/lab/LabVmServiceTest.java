package io.openaev.lab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.database.model.CloudProvider;
import io.openaev.lab.provider.LabProvider;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ConflictException;
import io.openaev.rest.exception.ElementNotFoundException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("Lab VM service")
class LabVmServiceTest {

  private static final String TENANT = "tenant-1";
  private static final LabVmDetails DETAILS =
      new LabVmDetails(
          "Training DVWA!", "A vulnerable app", "Azure", CloudProvider.AZURE, "dvwa", Set.of());

  @Mock private LabProvider labProvider;
  @Mock private LabAgentService labAgentService;
  @Mock private LabTemplateCatalog templateCatalog;
  @InjectMocks private LabVmService service;

  @BeforeEach
  void setUp() {
    ReflectionTestUtils.setField(service, "maxVms", 1);
  }

  @Test
  @DisplayName("Installs the agent in a VM named after the endpoint, in the background")
  void given_aDescribedVm_should_createItAndInstallTheAgent() {
    // Arrange
    when(labProvider.unavailableReason()).thenReturn(Optional.empty());
    when(labAgentService.agentInstaller(TENANT)).thenReturn("installer");

    // Act
    LabVmInstall install = service.install(TENANT, DETAILS);

    // Assert
    assertThat(install.status()).isEqualTo(LabVmInstallStatus.CREATING);
    assertThat(install.name()).matches("lab-training-dvw-[a-z0-9]{4}");
    verify(labProvider, timeout(2_000)).create(List.of(install.name()));
    verify(labProvider, timeout(2_000)).installAgent(install.name(), "installer");
  }

  @Test
  @DisplayName("Provisions the target before the agent when the entry has a template")
  void given_aTemplateWithProvisioning_should_provisionBeforeInstallingTheAgent() {
    // Arrange
    when(labProvider.unavailableReason()).thenReturn(Optional.empty());
    when(labAgentService.agentInstaller(TENANT)).thenReturn("installer");
    when(templateCatalog.provisioningScript("dvwa"))
        .thenReturn(Optional.of("docker compose up -d"));

    // Act
    LabVmInstall install = service.install(TENANT, DETAILS);

    // Assert
    InOrder inOrder = inOrder(labProvider);
    inOrder.verify(labProvider, timeout(2_000)).create(List.of(install.name()));
    inOrder.verify(labProvider, timeout(2_000)).provision(install.name(), "docker compose up -d");
    inOrder.verify(labProvider, timeout(2_000)).installAgent(install.name(), "installer");
  }

  @Test
  @DisplayName("A second VM is refused once the quota is reached")
  void given_theQuotaReached_should_refuseTheInstall() {
    // Arrange
    when(labProvider.unavailableReason()).thenReturn(Optional.empty());
    when(labAgentService.agentInstaller(any())).thenReturn("installer");
    service.install(TENANT, DETAILS);

    // Act & Assert
    assertThatThrownBy(() -> service.install(TENANT, DETAILS))
        .isInstanceOf(ConflictException.class);
  }

  @Test
  @DisplayName("A provider that cannot run says why, before anything is created")
  void given_anUnavailableProvider_should_refuseTheInstall() {
    // Arrange
    when(labProvider.unavailableReason()).thenReturn(Optional.of("Lima is not installed"));

    // Act & Assert
    assertThatThrownBy(() -> service.install(TENANT, DETAILS))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("Lima is not installed");
  }

  @Test
  @DisplayName(
      "An installation nobody started is not found, and neither is a VM that is no lab endpoint")
  void given_anUnknownName_should_notBeFound() {
    // Arrange
    when(labAgentService.releaseLabVm(eq(TENANT), any())).thenReturn(false);

    // Act & Assert
    assertThatThrownBy(() -> service.find(TENANT, "lab-unknown-1234"))
        .isInstanceOf(ElementNotFoundException.class);
    assertThatThrownBy(() -> service.remove(TENANT, "lab-unknown-1234"))
        .isInstanceOf(ElementNotFoundException.class);
  }
}
