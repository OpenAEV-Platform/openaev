package io.openaev.executors.openaev.service;

import static io.openaev.executors.ExecutorHelper.replaceArgs;
import static io.openaev.integration.impl.executors.openaev.OpenAEVExecutorIntegration.OPENAEV_EXECUTOR_NAME;
import static java.time.Instant.now;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.*;
import io.openaev.database.repository.AssetAgentJobRepository;
import io.openaev.executors.ExecutorContextService;
import io.openaev.rest.settings.PreviewFeature;
import io.openaev.service.PreviewFeatureService;
import io.openaev.service.account.AgentServiceAccountPrivilegeService;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@RequiredArgsConstructor
@Service(OPENAEV_EXECUTOR_NAME)
public class OpenAEVExecutorContextService extends ExecutorContextService {

  private final AssetAgentJobRepository assetAgentJobRepository;
  private final AgentServiceAccountPrivilegeService agentServiceAccountPrivilegeService;
  private final OpenAEVConfig openAEVConfig;
  private final PreviewFeatureService previewFeatureService;

  private String computeCommand(
      @NotNull final Inject inject,
      String agentId,
      Endpoint.PLATFORM_TYPE platform,
      Endpoint.PLATFORM_ARCH arch,
      String token) {
    Injector injector = inject.getInjector();
    if (injector == null) {
      // Fallback for legacy injects without inject_injector populated
      injector =
          inject
              .getInjectorContract()
              .map(InjectorContract::getFirstInjector)
              .orElseThrow(
                  () -> new UnsupportedOperationException("Inject does not have a contract"));
    }

    return switch (platform) {
      case Windows, Linux, MacOS -> {
        String executorCommandKey = platform.name() + "." + arch.name();
        String cmd = injector.getExecutorCommands().get(executorCommandKey);
        yield replaceArgs(
            platform,
            cmd,
            inject.getId(),
            agentId,
            inject.getTenant().getId(),
            token,
            openAEVConfig.getBaseUrlForAgent(),
            Integer.toString(openAEVConfig.getLogsMaxSize()),
            Boolean.toString(openAEVConfig.isUnsecuredCertificate()),
            Boolean.toString(openAEVConfig.isWithProxy()));
      }
      // The Android agent embeds its implant and runs it from the job's inject and agent ids: its
      // command is a marker with no placeholder to replace.
      case Android -> {
        if (!previewFeatureService.isFeatureEnabled(PreviewFeature.ANDROID_AGENT)) {
          throw new RuntimeException("Unsupported platform: " + platform);
        }
        String executorCommandKey = platform.name() + "." + arch.name();
        String cmd = injector.getExecutorCommands().get(executorCommandKey);
        if (cmd == null) {
          throw new RuntimeException("No executor command for " + executorCommandKey);
        }
        yield cmd;
      }
      default -> throw new RuntimeException("Unsupported platform: " + platform);
    };
  }

  public void launchExecutorSubprocess(
      @NotNull final Inject inject,
      @NotNull final Endpoint assetEndpoint,
      @NotNull final Agent agent,
      @NotNull final String token) {
    Endpoint.PLATFORM_TYPE platform = assetEndpoint.getPlatform();
    Endpoint.PLATFORM_ARCH arch = assetEndpoint.getArch();
    if (platform == null) {
      throw new RuntimeException("Unsupported null platform");
    }
    AssetAgentJob assetAgentJob = new AssetAgentJob();
    assetAgentJob.setCommand(computeCommand(inject, agent.getId(), platform, arch, token));
    assetAgentJob.setAgent(agent);
    assetAgentJob.setInject(inject);
    assetAgentJob.setTenant(inject.getTenant());
    assetAgentJob.setCreatedAt(now());
    assetAgentJobRepository.save(assetAgentJob);
  }

  public List<Agent> launchBatchExecutorSubprocess(
      Inject inject, Set<Agent> agents, InjectStatus injectStatus, String token) {
    return new ArrayList<>();
  }
}
