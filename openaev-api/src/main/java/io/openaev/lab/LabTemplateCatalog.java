package io.openaev.lab;

import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Maps a marketplace entry to the setup that turns a blank lab VM into the vulnerable target it
 * stands for. The map is fixed in the platform: an install sends only the entry id ({@link
 * LabVmDetails#template()}), never a script, so a client can never ask a lab VM to run arbitrary
 * commands. An entry with no template here is left a blank Ubuntu, as before.
 */
@Component
public class LabTemplateCatalog {

  /** A Vulhub environment: a folder of the repo, pinned to a commit, brought up with Docker. */
  private record VulhubTemplate(String path, int readyPort) {}

  private static final String VULHUB_REPO = "https://github.com/vulhub/vulhub.git";
  // Pinned so an install always provisions the same code, whatever moved on vulhub's master since.
  private static final String VULHUB_COMMIT = "9b90d4276f84feed6333286afeb7e1250379a1da";

  // Only verified entries ship: a collector would fill the rest, each with its folder and ready
  // port.
  private static final Map<String, VulhubTemplate> VULHUB_TEMPLATES =
      Map.of("vulhub-wordpress-wp2shell", new VulhubTemplate("wordpress/CVE-2026-63030", 8080));

  /**
   * The root script that sets up the target in the VM, empty when the entry needs no provisioning.
   */
  public Optional<String> provisioningScript(String templateId) {
    return Optional.ofNullable(VULHUB_TEMPLATES.get(templateId))
        .map(LabTemplateCatalog::vulhubScript);
  }

  private static String vulhubScript(VulhubTemplate template) {
    return """
        set -eu
        export DEBIAN_FRONTEND=noninteractive
        apt-get update -qq
        apt-get install -y -qq docker.io docker-compose-v2 git curl
        systemctl enable --now docker
        rm -rf /opt/lab-template
        git init -q /opt/lab-template
        cd /opt/lab-template
        git remote add origin %1$s
        git fetch -q --depth 1 origin %2$s
        git checkout -q FETCH_HEAD
        cd /opt/lab-template/%3$s
        docker compose up -d
        for _ in $(seq 1 120); do
          curl -fsS -o /dev/null "http://localhost:%4$d" && exit 0
          sleep 5
        done
        echo "Target did not answer on port %4$d after provisioning" >&2
        exit 1
        """
        .formatted(VULHUB_REPO, VULHUB_COMMIT, template.path(), template.readyPort());
  }
}
