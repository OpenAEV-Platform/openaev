package io.openaev.executors.mde.service;

import io.openaev.database.model.Executor;
import io.openaev.executors.edr.EdrAssetSync;
import io.openaev.executors.edr.EdrDevice;
import io.openaev.executors.edr.EdrGroup;
import io.openaev.executors.mde.client.MdeExecutorClient;
import io.openaev.executors.mde.config.MdeExecutorConfig;
import io.openaev.executors.mde.model.MdeDevice;
import io.openaev.executors.model.AgentRegisterInput;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RequiredArgsConstructor
public class MdeExecutorService implements Runnable {

  private final Executor executor;
  private final MdeExecutorClient client;
  private final MdeExecutorConfig config;
  private final EdrAssetSync assetSync;

  @Override
  public void run() {
    assetSync.sync(executor, this::readDevices);
  }

  private List<EdrDevice> readDevices() {
    log.info(
        "MDE device sync of executor {}, groups {}", executor.getId(), config.getDeviceGroup());
    MdeRecentActivity activity = MdeRecentActivity.read(client, config.getApiRegisterInterval());
    List<String> groupIds = EdrGroup.parseIds(config.getDeviceGroup());
    if (groupIds.isEmpty()) {
      List<MdeDevice> devices = client.devicesAll();
      log.info("MDE: {} devices, no group", devices.size());
      return EdrDevice.withoutGroup(toAgents(devices, activity));
    }
    return EdrGroup.readDevices(groupIds, groupId -> readGroup(groupId, activity));
  }

  private List<EdrDevice> readGroup(String groupId, MdeRecentActivity activity) {
    List<MdeDevice> devices = client.devices(groupId);
    // MDE cannot list its groups: the group name comes from its devices.
    String groupName =
        devices.stream()
            .map(MdeDevice::getRbacGroupName)
            .filter(name -> name != null && !name.isBlank())
            .findFirst()
            .orElse("MDE Device Group " + groupId);
    log.info("MDE: {} devices in group '{}'", devices.size(), groupName);
    return EdrDevice.inGroup(toAgents(devices, activity), new EdrGroup(groupId, groupName, null));
  }

  private List<AgentRegisterInput> toAgents(List<MdeDevice> devices, MdeRecentActivity activity) {
    return devices.stream().map(device -> toAgent(device, activity)).toList();
  }

  private AgentRegisterInput toAgent(MdeDevice device, MdeRecentActivity activity) {
    AgentRegisterInput input = EdrDevice.newAgent(executor, device.getId(), device.platform());
    input.setName(device.getComputerDnsName());
    input.setHostname(device.getComputerDnsName());
    input.setSeenIp(device.getLastExternalIpAddress());
    input.setIps(device.ips());
    input.setMacAddresses(device.macAddresses());
    input.setArch(device.arch());
    input.setLastSeen(activity.lastSeen(device));
    return input;
  }
}
