package io.openaev.api.lab;

import io.openaev.api.lab.dto.LabVmInstallInput;
import io.openaev.api.lab.dto.LabVmInstallOutput;
import io.openaev.database.model.CloudProvider;
import io.openaev.lab.LabVmDetails;
import io.openaev.lab.LabVmInstall;
import java.util.Map;
import java.util.Set;

public class LabVmInstallMapper {

  // Filigran and Lima are not clouds: their VMs have no cloud provider.
  private static final Map<String, CloudProvider> CLOUD_PROVIDERS =
      Map.of(
          "Azure", CloudProvider.AZURE,
          "GCP", CloudProvider.GCP,
          "AWS", CloudProvider.AWS);

  private LabVmInstallMapper() {}

  public static LabVmDetails toDetails(LabVmInstallInput input) {
    return new LabVmDetails(
        input.name().trim(),
        input.description(),
        input.provider(),
        CLOUD_PROVIDERS.get(input.provider()),
        input.template(),
        Set.copyOf(input.tagIds()));
  }

  public static LabVmInstallOutput toOutput(LabVmInstall install) {
    return new LabVmInstallOutput(
        install.name(), install.status(), install.endpointId(), install.error());
  }
}
