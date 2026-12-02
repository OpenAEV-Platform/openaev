package io.openaev.lab;

import static io.openaev.database.model.lab.LabRunStatus.DESTROYING;
import static io.openaev.database.model.lab.LabRunStatus.DONE;
import static io.openaev.database.model.lab.LabRunStatus.FAILED;
import static io.openaev.database.model.lab.LabRunStatus.RUNNING;

import io.openaev.config.OpenAEVConfig;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.ExecutionStatus;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.lab.LabRun;
import io.openaev.database.model.lab.LabRunMode;
import io.openaev.database.model.lab.LabRunStatus;
import io.openaev.database.repository.LabRunRepository;
import io.openaev.lab.provider.LabProvider;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ConflictException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.inject.service.InjectService;
import io.openaev.service.AgentService;
import io.openaev.service.EndpointService;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The steps of a lab run, each in the caller's transaction. {@code LabRunJob} calls them between
 * the provider calls, which take minutes and run outside any transaction.
 */
@Service
@RequiredArgsConstructor
public class LabRunService {

  public static final String VM_PREFIX = "vm-";
  private static final Pattern COPY_MARKS = Pattern.compile("^(\\[(dry-run|lab)] )+");
  private static final Pattern NOT_IN_A_NAME = Pattern.compile("[^a-z0-9]+");
  // Lima keeps sockets under ~/.lima/<name>/, and macOS caps a socket path near 104 characters.
  private static final int NAME_MAX_LENGTH = 20;
  private static final Set<String> LOCAL_HOSTS =
      Set.of("localhost", "127.0.0.1", "[::1]", "0.0.0.0");
  private static final Set<ExecutionStatus> IN_PROGRESS =
      EnumSet.of(
          ExecutionStatus.DRAFT,
          ExecutionStatus.QUEUING,
          ExecutionStatus.EXECUTING,
          ExecutionStatus.PENDING);

  private final LabRunRepository labRunRepository;
  private final LabAgentService labAgentService;
  private final InjectService injectService;
  private final AgentService agentService;
  private final EndpointService endpointService;
  private final LabProvider labProvider;
  private final OpenAEVConfig openAEVConfig;

  @Value("${openaev.lab.max-vms:3}")
  private int maxVms;

  /**
   * Under a scope of every tenant: whether a lab run gave this name to a VM, as opposed to a VM
   * made by hand. Only those are deleted as leftovers.
   */
  @Transactional(readOnly = true)
  public boolean isVmOfARun(String name) {
    return labRunRepository.countRunsWithVm(name) > 0;
  }

  /** The atomic testing's title as a VM name: lowercase letters, digits and dashes, short. */
  static String nameOf(String title) {
    String name =
        NOT_IN_A_NAME
            .matcher(COPY_MARKS.matcher(title).replaceFirst("").toLowerCase(Locale.ROOT))
            .replaceAll("-");
    name = name.substring(0, Math.min(name.length(), NAME_MAX_LENGTH)).replaceAll("^-+|-+$", "");
    return name.isEmpty() ? "atomic-testing" : name;
  }

  // -- LIST --

  /** Under a scope of every tenant: the runs the job moves on. */
  @Transactional(readOnly = true)
  public List<LabRun> findOpenRuns() {
    return labRunRepository.findByStatusIn(LabRunStatus.OPEN);
  }

  /**
   * The lab VMs the atomic testing can run on: endpoints tagged {@code lab}, not {@code
   * lab-destroyed}, of one of its payload's platforms, with an active agent. And what a dry run
   * would create.
   */
  @Transactional(readOnly = true)
  public LabVmChoice findLabVmChoice(TxCtx ctx, String atomicTestingId) {
    Inject atomicTesting = injectService.inject(ctx, atomicTestingId);
    return labVmChoice(atomicTesting.getTenant().getId(), atomicTesting);
  }

  /**
   * The lab run that executes this atomic testing, its copy.
   *
   * @throws ElementNotFoundException when the atomic testing runs on real assets
   */
  @Transactional(readOnly = true)
  public LabRun findRunOfCopy(TxCtx ctx, String atomicTestingId) {
    Inject copy = injectService.inject(ctx, atomicTestingId);
    return labRunRepository
        .findByTenantIdAndInjectId(copy.getTenant().getId(), copy.getId())
        .orElseThrow(() -> new ElementNotFoundException("No lab run for " + atomicTestingId));
  }

  // -- CREATE --

  /**
   * Runs the atomic testing on lab VMs: on the picked ones ({@code LAB_VMS}, queued at once), or on
   * VMs {@code LabRunJob} creates ({@code DISPOSABLE_VMS}, the dry run). The run executes a copy,
   * its title marked; with {@code relaunch}, the original is deleted as a relaunch does.
   *
   * @throws BadRequestException a picked asset is not a lab VM of a payload platform, or the
   *     provider runs none of the payload's platforms
   * @throws ConflictException a picked lab VM is used by an open run, or the quota is reached
   */
  @Transactional(rollbackFor = Exception.class)
  public LabRun createRun(
      TxCtx ctx,
      String atomicTestingId,
      LabRunMode mode,
      List<String> labAssetIds,
      boolean relaunch) {
    Inject atomicTesting = injectService.inject(ctx, atomicTestingId);
    LabVmChoice choice = labVmChoice(atomicTesting.getTenant().getId(), atomicTesting);
    return switch (mode) {
      case LAB_VMS -> runOnLabVms(atomicTesting, choice, labAssetIds, relaunch);
      case DISPOSABLE_VMS -> runOnDisposableVms(atomicTesting, choice, relaunch);
      case REAL_ASSETS ->
          throw new BadRequestException("A run on real assets is a launch, not a lab run");
    };
  }

  private LabRun runOnLabVms(
      Inject atomicTesting, LabVmChoice choice, List<String> labAssetIds, boolean relaunch) {
    Set<String> wanted = new HashSet<>(labAssetIds == null ? List.of() : labAssetIds);
    List<Endpoint> picked =
        choice.labVms().stream().filter(vm -> wanted.contains(vm.getId())).toList();
    if (wanted.isEmpty() || picked.size() != wanted.size()) {
      throw new BadRequestException(
          "Pick lab VMs: endpoints tagged lab, of one of the payload's platforms");
    }
    if (picked.stream().anyMatch(vm -> choice.busyAssetIds().contains(vm.getId()))) {
      throw new ConflictException("A picked lab VM is used by another lab run: one at a time");
    }
    Inject copy = injectService.createLabCopy(atomicTesting.getId(), "[lab] ", relaunch);
    LabRun run = newRun(atomicTesting, LabRunMode.LAB_VMS, RUNNING, copy);
    run.getAssets().addAll(picked);
    LabRun saved = labRunRepository.save(run);
    injectService.queueOnAssets(copy.getId(), new ArrayList<>(picked));
    return saved;
  }

  private LabRun runOnDisposableVms(Inject atomicTesting, LabVmChoice choice, boolean relaunch) {
    if (choice.unavailableReason() != null) {
      throw new BadRequestException(choice.unavailableReason());
    }
    if (choice.disposablePlatforms().isEmpty()) {
      throw new BadRequestException(noCreatablePlatform(labProvider.platforms()));
    }
    int requestedVms = choice.disposablePlatforms().size();
    if (choice.runningVms() + requestedVms > maxVms) {
      throw new ConflictException(quotaReached(choice.runningVms(), requestedVms));
    }
    Inject copy = injectService.createLabCopy(atomicTesting.getId(), "[dry-run] ", relaunch);
    return labRunRepository.save(
        newRun(atomicTesting, LabRunMode.DISPOSABLE_VMS, LabRunStatus.CREATING, copy));
  }

  private static LabRun newRun(
      Inject atomicTesting, LabRunMode mode, LabRunStatus status, Inject copy) {
    LabRun run = new LabRun();
    run.setTenant(atomicTesting.getTenant());
    run.setMode(mode);
    run.setStatus(status);
    run.setInject(copy);
    return run;
  }

  private LabVmChoice labVmChoice(String tenantId, Inject atomicTesting) {
    List<Endpoint.PLATFORM_TYPE> platforms = payloadPlatforms(atomicTesting);
    List<Endpoint> labVms =
        endpointService.endpointsByTag(tenantId, LabAgentService.LAB_TAG).stream()
            .filter(vm -> platforms.contains(vm.getPlatform()))
            .filter(vm -> vm.getAgents().stream().anyMatch(Agent::isActive))
            .filter(
                vm ->
                    vm.getTags().stream()
                        .noneMatch(tag -> LabAgentService.LAB_DESTROYED_TAG.equals(tag.getName())))
            .toList();
    Set<String> labVmIds = labVms.stream().map(Endpoint::getId).collect(Collectors.toSet());
    Set<String> busy =
        labVmIds.isEmpty()
            ? Set.of()
            : labRunRepository
                .findByTenantIdAndStatusInAndAssetIdIn(tenantId, LabRunStatus.OPEN, labVmIds)
                .stream()
                .flatMap(open -> open.getAssets().stream().map(asset -> asset.getId()))
                .filter(labVmIds::contains)
                .collect(Collectors.toSet());
    return new LabVmChoice(
        labVms,
        busy,
        creatablePlatforms(atomicTesting, labProvider.platforms()),
        runningVms(tenantId),
        maxVms,
        labProvider.unavailableReason().orElse(null));
  }

  // -- UPDATE --

  /**
   * Names one VM per platform of the payload among those the provider runs, and keeps the names on
   * the run before any VM exists: a crash then leaves VMs the job knows.
   *
   * @throws IllegalStateException when the VMs cannot reach the platform, when the provider runs
   *     none of the payload's platforms, or when the quota of VMs is reached
   */
  @Transactional(rollbackFor = Exception.class)
  public List<String> nameVms(
      String tenantId, String runId, Set<Endpoint.PLATFORM_TYPE> providerPlatforms) {
    LabRun run = findRun(tenantId, runId);
    requireAgentUrlReachableFromVms();
    int vmCount = creatablePlatforms(requireCopy(run), providerPlatforms).size();
    if (vmCount == 0) {
      throw new IllegalStateException(noCreatablePlatform(providerPlatforms));
    }
    int runningVms = runningVms(tenantId);
    if (runningVms + vmCount > maxVms) {
      throw new IllegalStateException(quotaReached(runningVms, vmCount));
    }
    // vm-<atomic testing>-<n>: the first numbers no open run of the tenant uses.
    Set<String> taken =
        labRunRepository.findByTenantIdAndStatusIn(tenantId, LabRunStatus.OPEN).stream()
            .flatMap(open -> Arrays.stream(open.getVms()))
            .collect(Collectors.toSet());
    String prefix = VM_PREFIX + nameOf(requireCopy(run).getTitle()) + "-";
    List<String> vms = new ArrayList<>();
    for (int n = 1; vms.size() < vmCount; n++) {
      if (!taken.contains(prefix + n)) {
        vms.add(prefix + n);
      }
    }
    run.setVms(vms.toArray(String[]::new));
    labRunRepository.save(run);
    return vms;
  }

  @Transactional(rollbackFor = Exception.class)
  public void moveTo(String tenantId, String runId, LabRunStatus status) {
    LabRun run = findRun(tenantId, runId);
    run.setStatus(status);
    labRunRepository.save(run);
  }

  /**
   * Once every VM's agent has registered: tags the endpoints {@code lab}, links them to the run,
   * and queues the copy of the atomic testing on them only.
   *
   * @return whether the run started
   */
  @Transactional(rollbackFor = Exception.class)
  public boolean startWhenAgentsRegistered(String tenantId, String runId) {
    LabRun run = findRun(tenantId, runId);
    List<Endpoint> endpoints =
        labAgentService.findRegisteredEndpoints(tenantId, List.of(run.getVms()));
    if (endpoints.size() < run.getVms().length) {
      return false;
    }
    labAgentService.tagLab(tenantId, endpoints.stream().map(Endpoint::getId).toList());
    run.getAssets().clear();
    run.getAssets().addAll(endpoints);
    injectService.queueOnAssets(requireCopy(run).getId(), new ArrayList<>(endpoints));
    run.setStatus(RUNNING);
    labRunRepository.save(run);
    return true;
  }

  /**
   * Once the copy has ended: a disposable run moves to {@code DESTROYING}, a run on lab VMs is
   * done.
   *
   * @return whether the copy has ended
   */
  @Transactional(rollbackFor = Exception.class)
  public boolean finishWhenCopyEnded(String tenantId, String runId) {
    LabRun run = findRun(tenantId, runId);
    // A copy deleted meanwhile has ended too.
    boolean ended =
        Optional.ofNullable(run.getInject())
            .map(copy -> copy.getStatus().map(this::isEnded).orElse(false))
            .orElse(true);
    if (!ended) {
      return false;
    }
    if (run.getMode() == LabRunMode.DISPOSABLE_VMS) {
      run.setStatus(DESTROYING);
      labRunRepository.save(run);
    } else {
      close(run);
    }
    return true;
  }

  /**
   * Records why the run failed. A run with VMs to delete moves to {@code DESTROYING}; the others,
   * and a run that failed while destroying, end {@code FAILED}.
   */
  @Transactional(rollbackFor = Exception.class)
  public void fail(String tenantId, String runId, String error) {
    LabRun run = findRun(tenantId, runId);
    run.setError(error);
    if (run.getStatus() != DESTROYING && run.getVms().length > 0) {
      run.setStatus(DESTROYING);
      labRunRepository.save(run);
    } else {
      close(run);
    }
  }

  /**
   * Tags the endpoints of the run's VMs {@code lab-destroyed} and sets their agents {@code
   * INACTIVE}: the VMs are about to be deleted. Found by hostname, so a run that failed before
   * linking its endpoints releases them too.
   *
   * @return the VMs to delete
   */
  @Transactional(rollbackFor = Exception.class)
  public List<String> releaseEndpoints(String tenantId, String runId) {
    LabRun run = findRun(tenantId, runId);
    List<String> vms = List.of(run.getVms());
    List<String> endpointIds =
        Stream.concat(
                run.getAssets().stream().map(asset -> asset.getId()),
                labAgentService.findRegisteredEndpoints(tenantId, vms).stream()
                    .map(Endpoint::getId))
            .distinct()
            .toList();
    if (!endpointIds.isEmpty()) {
      labAgentService.tagLabDestroyed(tenantId, endpointIds);
      agentService.deactivateAgentsOfAssets(tenantId, endpointIds);
    }
    return vms;
  }

  /** Ends the run: {@code DONE}, or {@code FAILED} when it recorded an error. */
  @Transactional(rollbackFor = Exception.class)
  public void close(String tenantId, String runId) {
    close(findRun(tenantId, runId));
  }

  private void close(LabRun run) {
    run.setStatus(run.getError() == null ? DONE : FAILED);
    run.setEndedAt(Instant.now());
    labRunRepository.save(run);
  }

  private LabRun findRun(String tenantId, String runId) {
    return labRunRepository
        .findByTenantIdAndId(tenantId, runId)
        .orElseThrow(() -> new ElementNotFoundException("Lab run not found: " + runId));
  }

  private boolean isEnded(InjectStatus status) {
    return !IN_PROGRESS.contains(status.getName());
  }

  private static Inject requireCopy(LabRun run) {
    if (run.getInject() == null) {
      throw new IllegalStateException("The atomic testing of the lab run was deleted");
    }
    return run.getInject();
  }

  private static List<Endpoint.PLATFORM_TYPE> payloadPlatforms(Inject atomicTesting) {
    return Arrays.stream(
            atomicTesting
                .getInjectorContract()
                .map(InjectorContract::getPlatforms)
                .orElse(new Endpoint.PLATFORM_TYPE[0]))
        .distinct()
        .toList();
  }

  /** The payload's platforms the provider runs: one VM each. */
  private static List<Endpoint.PLATFORM_TYPE> creatablePlatforms(
      Inject atomicTesting, Set<Endpoint.PLATFORM_TYPE> providerPlatforms) {
    return payloadPlatforms(atomicTesting).stream().filter(providerPlatforms::contains).toList();
  }

  private int runningVms(String tenantId) {
    return labRunRepository.findByTenantIdAndStatusIn(tenantId, LabRunStatus.OPEN).stream()
        .mapToInt(open -> open.getVms().length)
        .sum();
  }

  private static String noCreatablePlatform(Set<Endpoint.PLATFORM_TYPE> providerPlatforms) {
    return "The lab provider runs " + providerPlatforms + ", none of the payload's platforms";
  }

  private String quotaReached(int runningVms, int requestedVms) {
    return "Quota: "
        + runningVms
        + " lab VMs running + "
        + requestedVms
        + " requested > openaev.lab.max-vms="
        + maxVms;
  }

  private void requireAgentUrlReachableFromVms() {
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
}
