package io.openaev.lab;

import static io.openaev.service.EndpointService.SERVICE;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.Agent;
import io.openaev.database.model.AssetCategory;
import io.openaev.database.model.AssetSubCategory;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Tag;
import io.openaev.rest.tag.TagService;
import io.openaev.rest.tag.form.TagCreateInput;
import io.openaev.service.AgentService;
import io.openaev.service.EndpointService;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The agent of each lab VM: the platform's installer, the endpoint it registers, its tags. */
@Service
@RequiredArgsConstructor
public class LabAgentService {

  static final String LAB_TAG = "lab";
  // The green of the disposable lab mockups.
  static final String LAB_TAG_COLOR = "#4caf50";
  static final String LAB_DESTROYED_TAG = "lab-destroyed";
  static final String LAB_DESTROYED_TAG_COLOR = "#9e9e9e";
  private static final String LINUX = Endpoint.PLATFORM_TYPE.Linux.name().toLowerCase(Locale.ROOT);

  private static final Set<String> LOCAL_HOSTS =
      Set.of("localhost", "127.0.0.1", "[::1]", "0.0.0.0");

  private final EndpointService endpointService;
  private final AgentService agentService;
  private final AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  private final TagService tagService;
  private final OpenAEVConfig openAEVConfig;

  /**
   * @throws IllegalStateException when the VMs cannot reach the platform at the URL agents use
   */
  public void requireAgentUrlReachableFromVms() {
    String url = openAEVConfig.getBaseUrlForAgent();
    String host = url == null ? null : URI.create(url).getHost();
    if (host == null || LOCAL_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
      throw new IllegalStateException(
          "Lab VMs cannot reach the platform at "
              + url
              + ": set openaev.agent-url to an address they reach (http://host.lima.internal:8080"
              + " with Lima)");
    }
  }

  /**
   * The installer of the platform's install page, for a Linux system service: the token of the
   * tenant's agent service account, the URL agents use ({@code openaev.agent-url}).
   */
  @Transactional(readOnly = true)
  public String agentInstaller(String tenantId) {
    String token = agentServiceAccountPrivilegeService.getTokenUserServiceAccountByTenant(tenantId);
    try {
      return endpointService.generateInstallCommand(LINUX, token, SERVICE, null, null, tenantId);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot build the agent installer", e);
    }
  }

  /** The endpoints of these VMs whose agent is active: the agents that have registered. */
  @Transactional(readOnly = true)
  public List<Endpoint> findRegisteredEndpoints(String tenantId, List<String> vms) {
    return endpointService.endpointsByHostnames(tenantId, vms).stream()
        .filter(endpoint -> endpoint.getAgents().stream().anyMatch(Agent::isActive))
        .toList();
  }

  /** Tags the endpoints {@code lab}, so the Assets list tells them from the real ones. */
  @Transactional(rollbackFor = Exception.class)
  public void tagLab(String tenantId, List<String> endpointIds) {
    addTag(tenantId, endpointIds, LAB_TAG, LAB_TAG_COLOR);
  }

  /**
   * Tags the endpoints of deleted VMs {@code lab-destroyed}. They are kept, never deleted: deleting
   * an endpoint deletes the results of the tests that ran on it.
   */
  @Transactional(rollbackFor = Exception.class)
  public void tagLabDestroyed(String tenantId, List<String> endpointIds) {
    addTag(tenantId, endpointIds, LAB_DESTROYED_TAG, LAB_DESTROYED_TAG_COLOR);
  }

  /**
   * Gives the endpoint of a lab VM, once its agent has registered, what the person described: its
   * name, description, cloud provider and tags, next to the {@code lab} tag. The agent registered
   * the network identity: it is left as it is.
   */
  @Transactional(rollbackFor = Exception.class)
  public void describeLabVm(String tenantId, String endpointId, LabVmDetails details) {
    TagCreateInput labTag = new TagCreateInput();
    labTag.setName(LAB_TAG);
    labTag.setColor(LAB_TAG_COLOR);
    Set<Tag> tags = new HashSet<>(tagService.tagSet(List.copyOf(details.tagIds()), tenantId));
    tags.add(tagService.upsertTag(labTag, tenantId));
    for (Endpoint endpoint : endpointService.endpoints(List.of(endpointId), tenantId)) {
      endpoint.setName(details.name());
      endpoint.setDescription(details.description());
      endpoint.setCategory(AssetCategory.HOST);
      endpoint.setSubcategory(AssetSubCategory.VIRTUAL_MACHINE);
      endpoint.setCloudProvider(details.cloudProvider());
      endpoint.getMetadata().put("lab_provider", details.provider());
      endpoint.getMetadata().put("lab_vm_template", details.template());
      endpoint.getTags().addAll(tags);
      endpointService.updateEndpoint(endpoint);
    }
  }

  /**
   * The VM is about to be deleted: its endpoint is tagged {@code lab-destroyed} and its agent set
   * {@code INACTIVE}, as no heartbeat will come. Found by hostname, which is the VM name, among the
   * endpoints tagged {@code lab}: any other endpoint is left alone.
   *
   * @return whether a lab endpoint was released
   */
  @Transactional(rollbackFor = Exception.class)
  public boolean releaseLabVm(String tenantId, String vm) {
    List<String> endpointIds =
        endpointService.endpointsByHostnames(tenantId, List.of(vm)).stream()
            .filter(
                endpoint ->
                    endpoint.getTags().stream().anyMatch(tag -> LAB_TAG.equals(tag.getName())))
            .map(Endpoint::getId)
            .toList();
    if (endpointIds.isEmpty()) {
      return false;
    }
    addTag(tenantId, endpointIds, LAB_DESTROYED_TAG, LAB_DESTROYED_TAG_COLOR);
    agentService.deactivateAgentsOfAssets(tenantId, endpointIds);
    return true;
  }

  private void addTag(String tenantId, List<String> endpointIds, String name, String color) {
    TagCreateInput input = new TagCreateInput();
    input.setName(name);
    input.setColor(color);
    Tag tag = tagService.upsertTag(input, tenantId);
    for (Endpoint endpoint : endpointService.endpoints(endpointIds, tenantId)) {
      endpoint.getTags().add(tag);
      endpointService.updateEndpoint(endpoint);
    }
  }
}
