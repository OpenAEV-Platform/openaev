package io.openaev.utilstest;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.context.TenantContext;
import io.openaev.database.model.Tenant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;

@DisplayName("Default tenant extension")
class DefaultTenantExtensionTest {

  private static final String OTHER_TENANT = UUID.randomUUID().toString();

  private final DefaultTenantExtension extension = new DefaultTenantExtension();

  @Nested
  @DisplayName("Hooks")
  class CallbackHooks {

    @Test
    @DisplayName("A tenant left on the thread is replaced by the default one before a test")
    void given_otherTenantOnTheThread_should_setTheDefaultTenantBeforeEach() {
      // Arrange
      TenantContext.setCurrentTenant(OTHER_TENANT);

      // Act
      extension.beforeEach(null);

      // Assert
      assertThat(TenantContext.getCurrentTenant()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
      assertThat(TenantContext.hasCurrentTenant()).isTrue();
    }

    @Test
    @DisplayName("A tenant set by a test is cleared once the test is done")
    void given_tenantOnTheThread_should_clearItAfterEach() {
      // Arrange
      TenantContext.setCurrentTenant(OTHER_TENANT);

      // Act
      extension.afterEach(null);

      // Assert
      assertThat(TenantContext.hasCurrentTenant()).isFalse();
    }

    @Test
    @DisplayName("A tenant set by a class-level hook is cleared once the class is done")
    void given_tenantOnTheThread_should_clearItAfterAll() {
      // Arrange
      TenantContext.setCurrentTenant(OTHER_TENANT);

      // Act
      extension.afterAll(null);

      // Assert
      assertThat(TenantContext.hasCurrentTenant()).isFalse();
    }
  }

  /** Two tests in a fixed order, run through the extension autodetected by JUnit. */
  @Nested
  @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
  @DisplayName("Tests run in order")
  class TestsRunInOrder {

    @Test
    @Order(1)
    @DisplayName("The first test leaves another tenant on the thread")
    void given_testSetsAnotherTenant_should_seeItOnTheThread() {
      // Arrange / Act
      TenantContext.setCurrentTenant(OTHER_TENANT);

      // Assert
      assertThat(TenantContext.getCurrentTenant()).isEqualTo(OTHER_TENANT);
    }

    @Test
    @Order(2)
    @DisplayName("The next test starts on the default tenant")
    void given_earlierTestLeftAnotherTenant_should_startOnTheDefaultTenant() {
      // Assert
      assertThat(TenantContext.getCurrentTenant()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }
  }

  /**
   * Classes run in name order (junit-platform.properties): {@code FirstClassLeavesTenantInItsHook}
   * then {@code SecondClassReadsTheThread}.
   */
  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @DisplayName("Class whose own hook leaves a tenant")
  class FirstClassLeavesTenantInItsHook {

    @AfterAll
    void leaveATenant() {
      TenantContext.setCurrentTenant(OTHER_TENANT);
    }

    @Test
    void given_hookLeavesATenant_should_runTheClass() {
      assertThat(TenantContext.getCurrentTenant()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }
  }

  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  @DisplayName("Class that follows it")
  class SecondClassReadsTheThread {

    private boolean tenantOnTheThreadAtClassStart;

    @BeforeAll
    void readTheThread() {
      tenantOnTheThreadAtClassStart = TenantContext.hasCurrentTenant();
    }

    @Test
    @DisplayName("The thread carries no tenant when the class starts")
    void given_earlierClassLeftATenant_should_startWithNoTenantOnTheThread() {
      assertThat(tenantOnTheThreadAtClassStart).isFalse();
    }
  }
}
