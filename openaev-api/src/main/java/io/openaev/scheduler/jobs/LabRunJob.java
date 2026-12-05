package io.openaev.scheduler.jobs;

import static io.openaev.database.model.lab.LabRunStatus.INSTALLING;
import static io.openaev.database.model.lab.LabRunStatus.WAITING_AGENTS;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.lab.LabRunStatus;
import io.openaev.lab.LabAgentService;
import io.openaev.lab.LabRunService;
import io.openaev.lab.provider.LabProvider;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;
import org.springframework.stereotype.Component;

/**
 * Moves each open lab run one step forward ({@link LabRunStatus}), then deletes the VMs of lab runs
 * no open run owns. Does nothing while the {@code LAB} preview feature is off.
 *
 * <p>The provider calls (create the VMs, install the agents, delete the VMs) take seconds to
 * minutes: they run outside any transaction, between the short tenant-scoped transactions of {@link
 * LabRunService}. A step that fails records its error on the run, which then deletes its VMs.
 */
@Component
@RequiredArgsConstructor
@DisallowConcurrentExecution
@Slf4j
public class LabRunJob implements Job {

  public static final String LAB_RUN_JOB = "LabRunJob";
  public static final String LAB_RUN_TRIGGER = "LabRunTrigger";
  static final Duration WAITING_AGENTS_TIMEOUT = Duration.ofMinutes(10);
  static final Duration RUNNING_TIMEOUT = Duration.ofMinutes(30);

  private final PreviewFeatureService previewFeatureService;
  private final TenantScopedTransaction tenantTx;
  private final LabRunService labRunService;
  private final LabAgentService labAgentService;
  private final LabProvider labProvider;

  /** An open run, reduced to what its step needs outside the transaction that read it. */
  private record OpenRun(
      String id, String tenantId, LabRunStatus status, List<String> vms, Instant updatedAt) {}

  @Override
  public void execute(JobExecutionContext context) {
    if (!previewFeatureService.isFeatureEnabled(PreviewFeature.LAB)) {
      return;
    }
    List<OpenRun> runs = openRuns();
    if (runs.isEmpty()) {
      return;
    }
    runs.forEach(this::advance);
    deleteLeftoverVms();
  }

  private List<OpenRun> openRuns() {
    return tenantTx.execute(
        TxCtx.allTenants(),
        () ->
            labRunService.findOpenRuns().stream()
                .map(
                    run ->
                        new OpenRun(
                            run.getId(),
                            run.getTenant().getId(),
                            run.getStatus(),
                            List.of(run.getVms()),
                            run.getUpdatedAt()))
                .toList());
  }

  private void advance(OpenRun run) {
    TxCtx ctx = TxCtx.forTenant(run.tenantId());
    try {
      switch (run.status()) {
        case CREATING -> create(run, ctx);
        case INSTALLING -> install(run, run.vms(), ctx);
        case WAITING_AGENTS -> startOrTimeOut(run, ctx);
        case RUNNING -> finishOrTimeOut(run, ctx);
        case DESTROYING -> destroy(run, ctx);
        case DONE, FAILED -> {
          // Not open: never read here.
        }
      }
    } catch (Exception e) {
      log.warn("Lab run {} failed at {}: {}", run.id(), run.status(), e.getMessage(), e);
      tenantTx.execute(ctx, () -> labRunService.fail(run.tenantId(), run.id(), e.getMessage()));
    }
  }

  private void create(OpenRun run, TxCtx ctx) {
    labProvider
        .unavailableReason()
        .ifPresent(
            reason -> {
              throw new IllegalStateException(reason);
            });
    List<String> vms =
        tenantTx.execute(
            ctx, () -> labRunService.nameVms(run.tenantId(), run.id(), labProvider.platforms()));
    labProvider.create(vms);
    tenantTx.execute(ctx, () -> labRunService.moveTo(run.tenantId(), run.id(), INSTALLING));
    install(run, vms, ctx);
  }

  private void install(OpenRun run, List<String> vms, TxCtx ctx) {
    String installer =
        tenantTx.executeReadOnly(ctx, () -> labAgentService.agentInstaller(run.tenantId()));
    for (String vm : vms) {
      labProvider.installAgent(vm, installer);
    }
    tenantTx.execute(ctx, () -> labRunService.moveTo(run.tenantId(), run.id(), WAITING_AGENTS));
  }

  private void startOrTimeOut(OpenRun run, TxCtx ctx) {
    boolean started =
        tenantTx.execute(
            ctx, () -> labRunService.startWhenAgentsRegistered(run.tenantId(), run.id()));
    if (!started) {
      failAfter(run, WAITING_AGENTS_TIMEOUT, "The agents of " + run.vms() + " did not register");
    }
  }

  private void finishOrTimeOut(OpenRun run, TxCtx ctx) {
    boolean ended =
        tenantTx.execute(ctx, () -> labRunService.finishWhenCopyEnded(run.tenantId(), run.id()));
    if (!ended) {
      failAfter(run, RUNNING_TIMEOUT, "The atomic testing did not end");
    }
  }

  private static void failAfter(OpenRun run, Duration timeout, String reason) {
    if (run.updatedAt().plus(timeout).isBefore(Instant.now())) {
      throw new IllegalStateException(reason + " within " + timeout.toMinutes() + " minutes");
    }
  }

  private void destroy(OpenRun run, TxCtx ctx) {
    List<String> vms =
        tenantTx.execute(ctx, () -> labRunService.releaseEndpoints(run.tenantId(), run.id()));
    // A VM that failed to start was never created.
    List<String> existing = labProvider.list(LabRunService.VM_PREFIX);
    vms.stream().filter(existing::contains).forEach(labProvider::delete);
    tenantTx.execute(ctx, () -> labRunService.close(run.tenantId(), run.id()));
  }

  /** VMs a crash left behind: named by a lab run, owned by no open run. */
  private void deleteLeftoverVms() {
    try {
      Set<String> owned =
          openRuns().stream().flatMap(run -> run.vms().stream()).collect(Collectors.toSet());
      for (String vm : labProvider.list(LabRunService.VM_PREFIX)) {
        if (!owned.contains(vm)
            && tenantTx.execute(TxCtx.allTenants(), () -> labRunService.isVmOfARun(vm))) {
          log.info("Deleting lab VM {}: no open lab run owns it", vm);
          labProvider.delete(vm);
        }
      }
    } catch (Exception e) {
      log.warn("Could not delete the leftover lab VMs: {}", e.getMessage(), e);
    }
  }
}
