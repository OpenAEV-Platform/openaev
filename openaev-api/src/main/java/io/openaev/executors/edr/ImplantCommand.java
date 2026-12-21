package io.openaev.executors.edr;

import static io.openaev.executors.ExecutorHelper.ARCH_VARIABLE;
import static io.openaev.executors.ExecutorHelper.IMPLANT_BASE_NAME;
import static io.openaev.executors.ExecutorHelper.IMPLANT_LOCATION_UNIX;
import static io.openaev.executors.ExecutorHelper.IMPLANT_LOCATION_WINDOWS;
import static io.openaev.executors.ExecutorHelper.UNIX_ARCH;
import static io.openaev.executors.ExecutorHelper.WINDOWS_ARCH;
import static io.openaev.executors.ExecutorHelper.replaceArgs;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint.PLATFORM_ARCH;
import io.openaev.database.model.Endpoint.PLATFORM_TYPE;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Injector;
import java.util.UUID;
import java.util.regex.Matcher;

/**
 * The command that downloads the implant and runs the inject on a device. Each EDR only encodes it
 * its own way. The command finds the device architecture itself, before the download.
 *
 * @param windowsTemplatePrefix the EDR name in front of the key of its own Windows template
 */
public record ImplantCommand(String windowsTemplatePrefix) {

  public String build(
      OpenAEVConfig config,
      Injector injector,
      Inject inject,
      Agent agent,
      PLATFORM_TYPE platform,
      String token,
      String injectAuthorisation) {
    String template = injector.getExecutorCommands().get(templateKey(platform));
    String command =
        replaceArgs(
            platform,
            findArchOnDevice(template, platform),
            inject.getId(),
            agent.getId(),
            inject.getTenant().getId(),
            token,
            injectAuthorisation,
            config.getBaseUrlForAgent(),
            Integer.toString(config.getLogsMaxSize()),
            Boolean.toString(config.isUnsecuredCertificate()),
            Boolean.toString(config.isWithProxy()));
    return inNewFolder(command, platform);
  }

  private String templateKey(PLATFORM_TYPE platform) {
    String key = platform.name() + "." + PLATFORM_ARCH.x86_64.name();
    return platform == PLATFORM_TYPE.Windows ? windowsTemplatePrefix + "." + key : key;
  }

  // Only the download URL holds the architecture: ".../<platform>/x86_64?injectId="
  private static String findArchOnDevice(String template, PLATFORM_TYPE platform) {
    String urlArch = "/" + PLATFORM_ARCH.x86_64.name() + "?";
    // The backtick stops PowerShell from reading "?" as part of the variable name
    return platform == PLATFORM_TYPE.Windows
        ? WINDOWS_ARCH + template.replace(urlArch, "/" + ARCH_VARIABLE + "`?")
        : UNIX_ARCH + template.replace(urlArch, "/" + ARCH_VARIABLE + "?");
  }

  // Each run gets its own implant folder.
  private static String inNewFolder(String command, PLATFORM_TYPE platform) {
    String implantDirectory = IMPLANT_BASE_NAME + UUID.randomUUID();
    if (platform == PLATFORM_TYPE.Windows) {
      return command.replaceFirst(
          "\\$?x=.+location=.+;\\[Environment]::CurrentDirectory",
          Matcher.quoteReplacement(
              "$location="
                  + IMPLANT_LOCATION_WINDOWS
                  + implantDirectory
                  + "\";md $location -ea 0;[Environment]::CurrentDirectory"));
    }
    return command.replaceFirst(
        "\\$?x=.+location=.+;filename=",
        Matcher.quoteReplacement(
            "location="
                + IMPLANT_LOCATION_UNIX
                + implantDirectory
                + ";mkdir -p $location;filename="));
  }
}
