package io.openaev.executors.edr;

import static io.openaev.executors.ExecutorHelper.ARCH_VARIABLE;
import static io.openaev.executors.ExecutorHelper.UNIX_ARCH;
import static io.openaev.executors.ExecutorHelper.WINDOWS_ARCH;

import io.openaev.database.model.Agent;
import io.openaev.database.model.Endpoint;
import io.openaev.database.model.Endpoint.PLATFORM_ARCH;
import io.openaev.database.model.Endpoint.PLATFORM_TYPE;

/** Where the implant command takes the endpoint architecture from. */
public enum ArchSource {
  /** The architecture the EDR reported at sync. */
  AGENT {
    @Override
    PLATFORM_ARCH templateArch(Agent agent) {
      return ((Endpoint) agent.getAsset()).getArch();
    }

    @Override
    String adapt(String template, PLATFORM_TYPE platform) {
      return template;
    }
  },
  /** The EDR does not report it: the command detects it on the endpoint before downloading. */
  ENDPOINT {
    @Override
    PLATFORM_ARCH templateArch(Agent agent) {
      return PLATFORM_ARCH.x86_64;
    }

    @Override
    String adapt(String template, PLATFORM_TYPE platform) {
      // Only the implant download URL carries the architecture: ".../<platform>/x86_64?injectId="
      String urlArch = "/" + PLATFORM_ARCH.x86_64.name() + "?";
      // The backtick keeps PowerShell from reading the "?" as part of the variable name
      return platform == PLATFORM_TYPE.Windows
          ? WINDOWS_ARCH + template.replace(urlArch, "/" + ARCH_VARIABLE + "`?")
          : UNIX_ARCH + template.replace(urlArch, "/" + ARCH_VARIABLE + "?");
    }
  };

  abstract PLATFORM_ARCH templateArch(Agent agent);

  abstract String adapt(String template, PLATFORM_TYPE platform);
}
