package io.openaev.executors;

import io.openaev.database.model.Endpoint.PLATFORM_TYPE;

public class ExecutorHelper {

  private static final String WINDOWS_RUNTIMES_DIRECTORY = "\\runtimes\\";
  private static final String WINDOWS_PAYLOADS_DIRECTORY = "\\payloads\\";

  public static final String WINDOWS_LOCATION_PATH = "$PWD.Path";
  public static final String UNIX_LOCATION_PATH = "$(pwd)";
  public static final String WINDOWS_PAYLOAD_LOCATION_PATH =
      "$($PWD.Path.Replace('"
          + WINDOWS_RUNTIMES_DIRECTORY
          + "','"
          + WINDOWS_PAYLOADS_DIRECTORY
          + "'))";
  public static final String UNIX_PAYLOAD_LOCATION_PATH = "$(pwd | sed 's#/runtimes/#/payloads/#')";
  public static final String IMPLANT_BASE_NAME = "implant-";
  // Only used in Tanium / CS / Caldera executors, the native OpenAEV agent will determine a
  // relative path at its level
  public static final String IMPLANT_LOCATION_WINDOWS =
      "\"C:\\Program Files (x86)\\Filigran\\OAEV Agent" + WINDOWS_RUNTIMES_DIRECTORY;
  public static final String IMPLANT_LOCATION_UNIX = "/opt/openaev-agent/runtimes/";
  // Clean payloads older than 24 hours
  public static final String WINDOWS_CLEAN_PAYLOADS_COMMAND =
      "Get-ChildItem -Path \"C:\\Program Files (x86)\\Filigran\\OAEV Agent\\payloads\",\"C:\\Program Files (x86)\\Filigran\\OAEV Agent\\runtimes\" -Directory -Recurse | Where-Object {$_.CreationTime -lt (Get-Date).AddHours(-24)} | Remove-Item -Recurse -Force";
  public static final String UNIX_CLEAN_PAYLOADS_COMMAND =
      "find /opt/openaev-agent/payloads /opt/openaev-agent/runtimes -type d -mmin +1440 -exec rm -rf {} + 2>/dev/null";
  // Get arch from command
  public static final String ARCH_VARIABLE = "$architecture";
  public static final String WINDOWS_ARCH =
      "switch ($env:PROCESSOR_ARCHITECTURE) { \"AMD64\" {$architecture = \"x86_64\"; Break} \"ARM64\" {$architecture = \"arm64\"; Break} \"x86\" { switch ($env:PROCESSOR_ARCHITEW6432) { \"AMD64\" {$architecture = \"x86_64\"; Break} \"ARM64\" {$architecture = \"arm64\"; Break} } } };";
  public static final String UNIX_ARCH = "architecture=$(uname -m);";
  // PowerShell command for base64 implant command to decode
  public static final String POWERSHELL_CMD =
      "powershell.exe -ExecutionPolicy Bypass -WindowStyle Hidden -NonInteractive -NoProfile -encodedCommand ";

  private ExecutorHelper() {}

  public static final String INJECT_AUTHORISATION =
      " --inject-authorisation #{injectAuthorisation}";

  public static String replaceArgs(
      PLATFORM_TYPE platformType,
      String command,
      String injectId,
      String agentId,
      String tenantId,
      String token,
      String injectAuthorisation,
      String baseUrl,
      String maxSize,
      String unsecuredCertificate,
      String withProxy) {
    if (platformType == null
        || command == null
        || injectId == null
        || agentId == null
        || tenantId == null
        || token == null
        || baseUrl == null
        || maxSize == null
        || unsecuredCertificate == null
        || withProxy == null) {
      throw new IllegalArgumentException(
          "Platform type, command, injectId, tenantId, agentId, token, baseUrl, maxSize, unsecuredCertificate and withProxy must not be null.");
    }

    String location =
        switch (platformType) {
          case Windows -> WINDOWS_LOCATION_PATH;
          case Linux, MacOS -> UNIX_LOCATION_PATH;
          default ->
              throw new IllegalArgumentException("Unsupported platform type: " + platformType);
        };
    String payloadLocation =
        platformType == PLATFORM_TYPE.Windows
            ? WINDOWS_PAYLOAD_LOCATION_PATH
            : UNIX_PAYLOAD_LOCATION_PATH;

    String commandWithAuthorisation =
        injectAuthorisation == null
            ? command.replace(INJECT_AUTHORISATION, "")
            : command.replace("#{injectAuthorisation}", injectAuthorisation);
    return commandWithAuthorisation
        .replace("\"#{payload_location}\"", payloadLocation)
        .replace("#{payload_location}", payloadLocation)
        .replace("\"#{location}\"", location)
        .replace("#{location}", location)
        .replace("#{inject}", injectId)
        .replace("#{agent}", agentId)
        .replace("#{tenant}", tenantId)
        .replace("#{token}", token)
        .replace("#{baseUrl}", baseUrl)
        .replace("#{maxSize}", maxSize)
        .replace("#{unsecuredCertificate}", unsecuredCertificate)
        .replace("#{withProxy}", withProxy);
  }
}
