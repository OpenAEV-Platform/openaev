package io.openaev.executors.edr;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Asset;
import io.openaev.database.model.Executor;
import io.openaev.executors.ExecutorService;
import io.openaev.executors.model.AgentRegisterInput;
import io.openaev.service.AgentService;
import io.openaev.service.AssetGroupService;
import io.openaev.service.EndpointService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Updates the OpenAEV assets with the devices an EDR reports: endpoints, agents, asset groups. */
@Slf4j
@RequiredArgsConstructor
public class EdrAssetSync {

  private final EndpointService endpointService;
  private final AgentService agentService;
  private final AssetGroupService assetGroupService;
  private final ExecutorService executorService;
  private final TenantScopedTransaction tenantTx;

  /**
   * Reads the devices first, outside any transaction, then saves them in the executor's tenant. If
   * anything fails, it is logged and no heartbeat is sent.
   */
  public void sync(Executor executor, Supplier<List<EdrDevice>> readDevices) {
    try {
      List<EdrDevice> devices = readDevices.get();
      tenantTx.execute(
          TxCtx.forTenant(executor.getTenantId()),
          () -> {
            if (!devices.isEmpty()) {
              save(executor, devices);
            }
            executorService.heartbeat(executor);
            return null;
          });
    } catch (RuntimeException e) {
      log.error("Asset sync of executor {} failed: {}", executor.getId(), e.getMessage(), e);
    }
  }

  private void save(Executor executor, List<EdrDevice> devices) {
    Map<String, Asset> assetsByDeviceId = saveAgents(executor, devices);
    saveGroups(executor.getTenantId(), devices, assetsByDeviceId);
  }

  // A device in several groups comes once per group: save it once.
  private Map<String, Asset> saveAgents(Executor executor, List<EdrDevice> devices) {
    String tenantId = executor.getTenantId();
    Map<String, AgentRegisterInput> agentsByDeviceId = new LinkedHashMap<>();
    devices.forEach(device -> agentsByDeviceId.putIfAbsent(device.id(), device.agent()));
    List<Agent> agents =
        endpointService.syncAgentsEndpoints(
            new ArrayList<>(agentsByDeviceId.values()),
            agentService.getAgentsByExecutorIdAndTenantId(executor.getId(), tenantId),
            tenantId);
    return agents.stream()
        .collect(Collectors.toMap(Agent::getExternalReference, Agent::getAsset, (a, b) -> a));
  }

  private void saveGroups(
      String tenantId, List<EdrDevice> devices, Map<String, Asset> assetsByDeviceId) {
    Map<String, EdrGroup> groupsById = new LinkedHashMap<>();
    Map<String, Set<String>> deviceIdsByGroupId = new LinkedHashMap<>();
    for (EdrDevice device : devices) {
      for (EdrGroup group : device.groups()) {
        groupsById.putIfAbsent(group.id(), group);
        deviceIdsByGroupId.computeIfAbsent(group.id(), k -> new LinkedHashSet<>()).add(device.id());
      }
    }
    groupsById.forEach(
        (groupId, group) ->
            assetGroupService.syncExternalAssetGroup(
                tenantId,
                groupId,
                group.name(),
                group.description(),
                assetsOf(deviceIdsByGroupId.get(groupId), assetsByDeviceId)));
  }

  private static List<Asset> assetsOf(Set<String> deviceIds, Map<String, Asset> assetsByDeviceId) {
    return deviceIds.stream()
        .map(assetsByDeviceId::get)
        .filter(Objects::nonNull)
        .collect(Collectors.toCollection(ArrayList::new));
  }
}
