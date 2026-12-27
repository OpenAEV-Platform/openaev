import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Temporary: rendered command, output and exit code, with whichever classes are on the classpath. */
public class Evidence {

  static String before(String command) {
    String[] lines = command.split("\n");
    StringBuilder formattedCommand = new StringBuilder();
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i];
      String trimmedLine = line.trim();
      if (trimmedLine.isEmpty()) {
        continue;
      }
      formattedCommand.append(trimmedLine);
      boolean isLastLine = (i == lines.length - 1);
      boolean isAfterParentheses = trimmedLine.endsWith("(");
      boolean isBeforeParentheses = !isLastLine && lines[i + 1].trim().startsWith(")");
      if (!isAfterParentheses && !isBeforeParentheses && !isLastLine) {
        formattedCommand.append(" & ");
      } else {
        formattedCommand.append(" ");
      }
    }
    return formattedCommand.toString();
  }

  static void run(String name, String template, Map<String, String> args) throws Exception {
    String joined;
    try {
      joined =
          (String)
              Class.forName("io.openaev.utils.command.CmdTemplate")
                  .getMethod("toSingleLine", String.class)
                  .invoke(null, template);
    } catch (ClassNotFoundException e) {
      joined = before(template);
    }
    var binder = io.openaev.utils.command.CommandArgumentBinder.forExecutor("cmd");
    new TreeMap<>(args).forEach(binder::bind);
    String rendered = binder.render(joined);
    String line = "cmd /V /C setlocal & " + rendered + " & exit /b errorlevel";
    Process p =
        new ProcessBuilder(new ArrayList<>(List.of(line.split(" ", -1))))
            .redirectErrorStream(true)
            .start();
    p.getOutputStream().close();
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    System.out.println("## " + name);
    System.out.println("   line: " + line);
    System.out.println(
        "   out:  " + out.lines().map(String::strip).filter(l -> !l.isEmpty()).toList());
    System.out.println("   exit: " + p.waitFor());
  }

  public static void main(String[] a) throws Exception {
    String t1078 =
        "if #{r} NEQ 1 (echo Note: set r to disable access)\n"
            + "if #{r} EQU 1 (echo reg delete 1)\nif #{r} EQU 1 (echo reg delete 2)";
    run("cleanup guard, 1", t1078, Map.of("r", "1"));
    run("cleanup guard, 0", t1078, Map.of("r", "0"));
    run("reboot guard, 0", "echo reg add\nif #{reboot} NEQ 0 echo shutdown", Map.of("reboot", "0"));
    run("reboot guard, 1", "echo reg add\nif #{reboot} NEQ 0 echo shutdown", Map.of("reboot", "1"));
    run(
        "backup then replace",
        "IF NOT EXIST C:\\nope (echo backup) ELSE ( pushd )\necho takeown\necho replace",
        Map.of());
    run(
        "nested",
        "if 1==1 (\nif 1==2 (echo inner)\necho rest\n)\necho end",
        Map.of());
    run("for", "for %i in (1 2) do @echo %i\necho B", Map.of());
    run("for alone", "for %i in (1 2) do @echo %i", Map.of());
    run("rem line", "echo A\nrem note\necho B", Map.of());
    run("rem in a block", "if 1==1 (\nrem note\necho A\n)\necho B", Map.of());
    run("echo (", "echo ^(\necho B", Map.of());
    run("exit: failure then false if", "cmd /c exit 5\nif 1==2 (echo A)", Map.of());
    run("exit: failure then true if", "cmd /c exit 5\nif 1==1 (echo A)", Map.of());
    run("exit: failure inside if", "if 1==1 (cmd /c exit 5)", Map.of());
    run("exit: unknown command then false if", "nosuchcommand\nif 1==2 (echo A)", Map.of());
    run("exit: false if alone", "if 1==2 (echo A)", Map.of());
    run("exit: empty argument, false if", "if #{x}==1 echo A", Map.of("x", ""));
    // Values cmd changes whatever the template does
    run("value: empty", "echo #{x}", Map.of("x", ""));
    run("value: percent", "echo #{x}", Map.of("x", "100%"));
    run("value: percents", "echo #{x}", Map.of("x", "%OS%"));
    run("value: exclamation", "echo #{x}", Map.of("x", "a!b"));
    run("value: caret", "echo #{x}", Map.of("x", "a^b"));
  }
}
