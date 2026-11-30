package io.openaev.collectors.expectations_expiration_manager.service;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** The tenants whose expiration manager is started on this node. */
@Component
public class ExpirationManagerTenants {

  private final Set<String> started = ConcurrentHashMap.newKeySet();

  public void start(String tenantId) {
    started.add(tenantId);
  }

  public void stop(String tenantId) {
    started.remove(tenantId);
  }

  public List<String> started() {
    return List.copyOf(started);
  }
}
