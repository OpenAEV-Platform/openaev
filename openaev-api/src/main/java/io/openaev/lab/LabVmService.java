package io.openaev.lab;

import io.openaev.database.model.Endpoint;
import io.openaev.lab.provider.LabProvider;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ConflictException;
import io.openaev.rest.exception.ElementNotFoundException;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lab VMs installed one by one, from the VM marketplace: each is a VM of the lab provider with the
 * platform's agent, whatever the provider the person picked. The creation takes minutes, so it runs
 * on its own thread, outside any transaction: the caller follows it with {@link #find}.
 *
 * <p>The installations are kept in memory: a restart of the platform forgets the ones still in
 * progress, not the VMs and endpoints they created.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LabVmService {

  static final String VM_PREFIX = "lab-";
  private static final Pattern NOT_IN_A_NAME = Pattern.compile("[^a-z0-9]+");
  // Lima keeps sockets under ~/.lima/<name>/, and macOS caps a socket path near 104 characters.
  private static final int NAME_MAX_LENGTH = 12;
  private static final String SUFFIX_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";
  private static final int SUFFIX_LENGTH = 4;

  private final LabProvider labProvider;
  private final LabAgentService labAgentService;
  private final LabTemplateCatalog templateCatalog;

  @Value("${openaev.lab.max-vms:3}")
  private int maxVms;

  private final Map<String, LabVmInstall> installs = new ConcurrentHashMap<>();
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

  @PreDestroy
  void shutdown() {
    executor.shutdownNow();
  }

  // -- READ --

  /**
   * Where an installation stands. Once the agent has registered, the endpoint takes what the person
   * described and the installation is {@code READY}.
   *
   * @throws ElementNotFoundException when no installation of this name is known
   */
  @Transactional(rollbackFor = Exception.class)
  public LabVmInstall find(String tenantId, String name) {
    LabVmInstall install = installs.get(key(tenantId, name));
    if (install == null) {
      throw new ElementNotFoundException("No lab VM installation named " + name);
    }
    if (install.status() != LabVmInstallStatus.WAITING_AGENT) {
      return install;
    }
    List<Endpoint> registered = labAgentService.findRegisteredEndpoints(tenantId, List.of(name));
    if (registered.isEmpty()) {
      return install;
    }
    String endpointId = registered.getFirst().getId();
    labAgentService.describeLabVm(tenantId, endpointId, install.details());
    LabVmInstall ready = install.ready(endpointId);
    installs.put(key(tenantId, name), ready);
    return ready;
  }

  // -- CREATE --

  /**
   * Starts the installation of a lab VM: the VM, then the agent in it.
   *
   * @throws BadRequestException when the lab provider is unavailable, or the VMs cannot reach the
   *     platform
   * @throws ConflictException when the quota of lab VMs is reached
   */
  @Transactional(rollbackFor = Exception.class)
  public LabVmInstall install(String tenantId, LabVmDetails details) {
    labProvider
        .unavailableReason()
        .ifPresent(
            reason -> {
              throw new BadRequestException(reason);
            });
    try {
      labAgentService.requireAgentUrlReachableFromVms();
    } catch (IllegalStateException e) {
      throw new BadRequestException(e.getMessage());
    }
    long running = installs.keySet().stream().filter(key -> key.startsWith(tenantId + "/")).count();
    if (running + 1 > maxVms) {
      throw new ConflictException(
          "Quota: " + running + " lab VMs + 1 requested > openaev.lab.max-vms=" + maxVms);
    }
    String name = newName(details.name());
    String installer = labAgentService.agentInstaller(tenantId);
    LabVmInstall install = new LabVmInstall(name, LabVmInstallStatus.CREATING, details, null, null);
    installs.put(key(tenantId, name), install);
    executor.submit(() -> create(tenantId, name, installer, details.template()));
    return install;
  }

  // -- DELETE --

  /**
   * Deletes the VM: its endpoint is kept, tagged {@code lab-destroyed}, with its results.
   *
   * @throws ConflictException when the VM is still being created
   * @throws ElementNotFoundException when the name is neither an installation nor a lab endpoint
   */
  @Transactional(rollbackFor = Exception.class)
  public void remove(String tenantId, String name) {
    LabVmInstall install = installs.get(key(tenantId, name));
    if (install != null && inProgress(install)) {
      throw new ConflictException("The lab VM " + name + " is still being installed");
    }
    boolean released = labAgentService.releaseLabVm(tenantId, name);
    if (install == null && !released) {
      throw new ElementNotFoundException("No lab VM named " + name);
    }
    installs.remove(key(tenantId, name));
    executor.submit(() -> delete(name));
  }

  private static boolean inProgress(LabVmInstall install) {
    return install.status() == LabVmInstallStatus.CREATING
        || install.status() == LabVmInstallStatus.PROVISIONING
        || install.status() == LabVmInstallStatus.INSTALLING;
  }

  // -- Off the request: the provider calls, outside any transaction --

  private void create(String tenantId, String name, String installer, String templateId) {
    String key = key(tenantId, name);
    try {
      labProvider.create(List.of(name));
      templateCatalog
          .provisioningScript(templateId)
          .ifPresent(
              script -> {
                installs.computeIfPresent(
                    key, (k, install) -> install.moveTo(LabVmInstallStatus.PROVISIONING));
                labProvider.provision(name, script);
              });
      installs.computeIfPresent(key, (k, install) -> install.moveTo(LabVmInstallStatus.INSTALLING));
      labProvider.installAgent(name, installer);
      installs.computeIfPresent(
          key, (k, install) -> install.moveTo(LabVmInstallStatus.WAITING_AGENT));
    } catch (Exception e) {
      log.warn("Lab VM {} failed to install: {}", name, e.getMessage(), e);
      installs.computeIfPresent(key, (k, install) -> install.failed(e.getMessage()));
      delete(name);
    }
  }

  private void delete(String name) {
    try {
      if (labProvider.list(VM_PREFIX).contains(name)) {
        labProvider.delete(name);
      }
    } catch (Exception e) {
      log.warn("Could not delete the lab VM {}: {}", name, e.getMessage(), e);
    }
  }

  private static String key(String tenantId, String name) {
    return tenantId + "/" + name;
  }

  /**
   * lab-&lt;the name as a slug&gt;-&lt;4 random characters&gt;: unique, and a valid VM and host
   * name.
   */
  private static String newName(String title) {
    String slug = NOT_IN_A_NAME.matcher(title.toLowerCase(Locale.ROOT)).replaceAll("-");
    slug = slug.substring(0, Math.min(slug.length(), NAME_MAX_LENGTH)).replaceAll("^-+|-+$", "");
    StringBuilder suffix = new StringBuilder();
    for (int i = 0; i < SUFFIX_LENGTH; i++) {
      suffix.append(
          SUFFIX_ALPHABET.charAt(ThreadLocalRandom.current().nextInt(SUFFIX_ALPHABET.length())));
    }
    return VM_PREFIX + (slug.isEmpty() ? "vm" : slug) + "-" + suffix;
  }
}
