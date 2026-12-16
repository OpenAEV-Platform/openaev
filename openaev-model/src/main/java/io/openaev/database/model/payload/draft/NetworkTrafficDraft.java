package io.openaev.database.model.payload.draft;

import io.openaev.database.model.NetworkTraffic;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@DiscriminatorValue(NetworkTraffic.NETWORK_TRAFFIC_TYPE)
public class NetworkTrafficDraft extends PayloadDraft {

  @Column(name = "network_traffic_ip_src")
  @NotNull
  private String ipSrc;

  @Column(name = "network_traffic_ip_dst")
  @NotNull
  private String ipDst;

  @Column(name = "network_traffic_port_src")
  @NotNull
  private Integer portSrc;

  @Column(name = "network_traffic_port_dst")
  @NotNull
  private Integer portDst;

  @Column(name = "network_traffic_protocol")
  @NotNull
  private String protocol;
}
