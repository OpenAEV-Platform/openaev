package io.openaev.utilstest;

import io.openaev.context.TenantContext;
import io.openaev.database.model.Tenant;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Gives every test the default tenant on its thread and clears the thread once the test, and then
 * the class, is done. Registered for every test class (JUnit extension autodetection), so a class
 * that sets another tenant on the thread, in a test, a fixture method or a class-level hook, leaves
 * nothing for the next class: surefire runs all of them on one thread.
 */
public class DefaultTenantExtension
    implements BeforeEachCallback, AfterEachCallback, AfterAllCallback {

  @Override
  public void beforeEach(ExtensionContext context) {
    TenantContext.setCurrentTenant(Tenant.DEFAULT_TENANT_UUID);
  }

  @Override
  public void afterEach(ExtensionContext context) {
    TenantContext.clearCurrentTenant();
  }

  /** Runs after the class's own {@code @AfterAll} methods, which {@code afterEach} does not see. */
  @Override
  public void afterAll(ExtensionContext context) {
    TenantContext.clearCurrentTenant();
  }
}
