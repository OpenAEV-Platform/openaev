package io.openaev.api.lab;

import io.openaev.api.lab.dto.LabDisposableOutput;
import io.openaev.api.lab.dto.LabRunOutput;
import io.openaev.api.lab.dto.LabVmOutput;
import io.openaev.api.lab.dto.LabVmsOutput;
import io.openaev.database.model.lab.LabRun;
import io.openaev.lab.LabVmChoice;
import java.util.List;

public class LabRunMapper {

  private LabRunMapper() {}

  public static LabRunOutput toOutput(LabRun run) {
    return new LabRunOutput(
        run.getId(),
        run.getMode(),
        run.getStatus(),
        run.getInject().getId(),
        List.of(run.getVms()),
        run.getError());
  }

  public static LabVmsOutput toOutput(LabVmChoice choice) {
    return new LabVmsOutput(
        choice.labVms().stream()
            .map(
                vm ->
                    new LabVmOutput(
                        vm.getId(),
                        vm.getName(),
                        vm.getPlatform(),
                        vm.getArch(),
                        choice.busyAssetIds().contains(vm.getId())))
            .toList(),
        new LabDisposableOutput(
            choice.disposablePlatforms(),
            choice.runningVms(),
            choice.maxVms(),
            choice.unavailableReason()));
  }
}
