package io.openaev.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantContext;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.CatalogConnector;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.CatalogConnectorRepository;
import io.openaev.utils.fixtures.CatalogConnectorFixture;
import io.openaev.utils.fixtures.UserFixture;
import io.openaev.utilstest.WithoutTenantScope;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationEventMulticaster;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A grant check in a tenant runs on the transaction that called it, and the entity events of the
 * rows the transaction writes afterwards attribute their writes as they did before the check. The
 * transaction here holds no tenant scope, as a transaction opened outside the request aspect does.
 *
 * <p>NOT {@code @Transactional}: the test opens the transaction itself, so it starts with no scope.
 */
@WithoutTenantScope
@DisplayName("Entity events after a grant check in a tenant")
class GrantCheckEventAttributionTest extends IntegrationTest {

  @Autowired private GrantService grantService;
  @Autowired private PermissionService permissionService;
  @Autowired private CatalogConnectorRepository catalogConnectorRepository;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private EntityManager manager;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ConfigurableApplicationContext applicationContext;

  private final List<BaseEvent> publishedEvents = new CopyOnWriteArrayList<>();
  private final ApplicationListener<PayloadApplicationEvent<?>> eventRecorder =
      event -> {
        if (event.getPayload() instanceof BaseEvent baseEvent
            && baseEvent.getInstance() instanceof CatalogConnector) {
          publishedEvents.add(baseEvent);
        }
      };

  private String tenantId;

  @BeforeEach
  void seedTenantAndRecordEvents() {
    tenantId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
            + " VALUES (?, ?, now(), now())",
        tenantId,
        "grant-event-" + tenantId);
    TenantContext.clearCurrentTenant();
    applicationContext.addApplicationListener(eventRecorder);
  }

  @AfterEach
  void cleanUp() {
    applicationContext
        .getBean(
            AbstractApplicationContext.APPLICATION_EVENT_MULTICASTER_BEAN_NAME,
            ApplicationEventMulticaster.class)
        .removeApplicationListener(eventRecorder);
    publishedEvents.forEach(
        event ->
            jdbc.update(
                "DELETE FROM catalog_connectors WHERE catalog_connector_id = ?",
                event.getInstance().getId()));
    publishedEvents.clear();
    jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", tenantId);
  }

  private BaseEvent eventOf(String slug) {
    return publishedEvents.stream()
        .filter(event -> ((CatalogConnector) event.getInstance()).getSlug().equals(slug))
        .findFirst()
        .orElseThrow();
  }

  @Nested
  @DisplayName("On a transaction that holds no scope")
  class NoScope {

    @Test
    @DisplayName(
        "given a grant check in a tenant, should attribute the events of the rows written after it"
            + " as those written before it")
    void given_grantCheckInATenant_should_attributeLaterEventsAsEarlierOnes() {
      // Arrange
      String slugBefore = "grant-event-before-" + UUID.randomUUID();
      String slugAfter = "grant-event-after-" + UUID.randomUUID();
      User view = permissionService.rightsIn(viewedUser(), tenantId);

      // Act
      new TransactionTemplate(transactionManager)
          .executeWithoutResult(
              status -> {
                catalogConnectorRepository.save(connector(slugBefore));
                manager.flush();
                grantService.hasReadGrant(UUID.randomUUID().toString(), view);
                catalogConnectorRepository.save(connector(slugAfter));
                manager.flush();
              });

      // Assert
      BaseEvent before = eventOf(slugBefore);
      BaseEvent after = eventOf(slugAfter);
      assertThat(before.isTenantAttributed()).isTrue();
      assertThat(before.getTenantId()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
      assertThat(after.isTenantAttributed()).isTrue();
      assertThat(after.getTenantId()).isEqualTo(before.getTenantId());
    }
  }

  private static User viewedUser() {
    User user = UserFixture.getUserWithDefaultEmail();
    user.setId(UUID.randomUUID().toString());
    return user;
  }

  private static CatalogConnector connector(String slug) {
    CatalogConnector connector = CatalogConnectorFixture.createCatalogConnectorWithClassName(slug);
    connector.setSlug(slug);
    return connector;
  }
}
