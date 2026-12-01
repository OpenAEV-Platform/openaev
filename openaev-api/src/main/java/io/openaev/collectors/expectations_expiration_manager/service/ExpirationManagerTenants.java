package io.openaev.collectors.expectations_expiration_manager.service;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** The tenants enrolled in the expectation expiration job on this node. */
@Component
public class ExpirationManagerTenants {

  private final Set<String> enrolled = ConcurrentHashMap.newKeySet();

  public void enroll(String tenantId) {
    enrolled.add(tenantId);
  }

  public void withdraw(String tenantId) {
    enrolled.remove(tenantId);
  }

  public List<String> enrolled() {
    return List.copyOf(enrolled);
  }
}
