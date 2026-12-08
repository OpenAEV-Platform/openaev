package io.openaev.executors.mde.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.openaev.database.model.Endpoint;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class MdeDevice {

  /** The MDE device id: 40 lowercase hex characters. */
  private String id;

  private String computerDnsName;
  private String osPlatform;
  private String osArchitecture;
  private String version;
  private String lastIpAddress;
  private String lastExternalIpAddress;
  private String rbacGroupId;
  private String rbacGroupName;
  private String healthStatus;
  private String lastSeen;
  private String agentVersion;
  private List<MdeIpAddress> ipAddresses;

  public Endpoint.PLATFORM_TYPE platform() {
    if (osPlatform == null) return Endpoint.PLATFORM_TYPE.Unknown;
    return switch (osPlatform) {
      case "Windows10",
              "Windows11",
              "WindowsServer2016",
              "WindowsServer2019",
              "WindowsServer2022",
              "Windows" ->
          Endpoint.PLATFORM_TYPE.Windows;
      case "Linux", "Ubuntu", "Debian", "RHEL", "CentOS", "Fedora", "SLES" ->
          Endpoint.PLATFORM_TYPE.Linux;
      case "macOS", "MacOS", "Mac" -> Endpoint.PLATFORM_TYPE.MacOS;
      default -> Endpoint.PLATFORM_TYPE.Unknown;
    };
  }

  public Endpoint.PLATFORM_ARCH arch() {
    if (osArchitecture == null) return Endpoint.PLATFORM_ARCH.x86_64;
    return switch (osArchitecture) {
      case "64-bit", "x64", "x86_64" -> Endpoint.PLATFORM_ARCH.x86_64;
      case "Arm64", "arm64" -> Endpoint.PLATFORM_ARCH.arm64;
      default -> Endpoint.PLATFORM_ARCH.x86_64;
    };
  }

  public String[] ips() {
    return Stream.concat(
            Stream.of(lastIpAddress), networkAddresses().map(MdeIpAddress::getIpAddress))
        .filter(Objects::nonNull)
        .toArray(String[]::new);
  }

  public String[] macAddresses() {
    return networkAddresses()
        .map(MdeIpAddress::getMacAddress)
        .filter(Objects::nonNull)
        .toArray(String[]::new);
  }

  private Stream<MdeIpAddress> networkAddresses() {
    return ipAddresses == null ? Stream.empty() : ipAddresses.stream();
  }

  @Data
  @JsonIgnoreProperties(ignoreUnknown = true)
  public static class MdeIpAddress {
    private String ipAddress;
    private String macAddress;
  }
}
