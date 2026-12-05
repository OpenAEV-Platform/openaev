package io.openaev.lab.provider;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * The script that runs one Lima operation: {@code lima-vm.ps1} on a Windows host, {@code
 * lima-vm.sh} anywhere else. Both are classpath resources, copied to a temporary file the first
 * time they are needed, as a script cannot run from inside the jar.
 */
@Component
public class LimaScript {

  private final boolean windows;
  private volatile Path script;

  public LimaScript() {
    this(System.getProperty("os.name", "").startsWith("Windows"));
  }

  LimaScript(boolean windows) {
    this.windows = windows;
  }

  /** The command line of an operation: {@code version}, {@code start}, {@code shell}... */
  public List<String> command(String action, String... args) {
    List<String> command = new ArrayList<>();
    if (windows) {
      command.addAll(
          List.of("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File"));
    } else {
      command.add("sh");
    }
    command.add(scriptFile().toString());
    command.add(action);
    command.addAll(List.of(args));
    return command;
  }

  private Path scriptFile() {
    Path file = script;
    if (file == null) {
      synchronized (this) {
        if (script == null) {
          script = extract(windows ? "lima-vm.ps1" : "lima-vm.sh");
        }
        file = script;
      }
    }
    return file;
  }

  private static Path extract(String name) {
    try (InputStream in = new ClassPathResource("lab/" + name).getInputStream()) {
      Path file = Files.createTempFile("openaev-", "-" + name);
      Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
      file.toFile().deleteOnExit();
      return file;
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot extract the Lima script " + name, e);
    }
  }
}
