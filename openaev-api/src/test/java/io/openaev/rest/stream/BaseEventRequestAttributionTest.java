package io.openaev.rest.stream;

import static io.openaev.database.audit.ModelBaseListener.DATA_UPDATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TenantContext;
import io.openaev.context.TransactionTenantScope;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.Tag;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.helper.ObjectMapperHelper;
import io.openaev.utils.fixtures.TagFixture;
import io.openaev.utils.fixtures.UserFixture;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@DisplayName("Tenant of the events a request publishes")
class BaseEventRequestAttributionTest {

  private static final String WRITE_TENANT = "tenant-write";
  private static final String AMBIENT_TENANT = "tenant-ambient";
  private static final String OTHER_TENANT = "tenant-other";
  private static final String EARLIER_TENANT = "0-tenant-earlier";

  private final ObjectMapper mapper = ObjectMapperHelper.openAEVJsonMapper();
  private final MockHttpServletRequest request = new MockHttpServletRequest();

  @BeforeEach
  void inARequestWhoseThreadCarriesAnotherTenant() {
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    TenantContext.setCurrentTenant(AMBIENT_TENANT);
  }

  @AfterEach
  void clear() {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.getSynchronizations()
          .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
      TransactionSynchronizationManager.clear();
    }
    RequestContextHolder.resetRequestAttributes();
    TenantContext.clearCurrentTenant();
  }

  /**
   * Opens a transaction on the thread and writes {@code scope} into it, as the transaction aspect
   * does for the {@code TxCtx} of a request.
   */
  private static void inATransactionScopedTo(String scope) {
    TransactionSynchronizationManager.initSynchronization();
    TransactionSynchronizationManager.setActualTransactionActive(true);
    TransactionTenantScope.write(mock(EntityManager.class, RETURNS_DEEP_STUBS), scope);
  }

  private static User savedUser() {
    User user = UserFixture.getUserWithDefaultEmail();
    user.setId(UUID.randomUUID().toString());
    return user;
  }

  @Nested
  @DisplayName("After a request attributed the events of users to a tenant")
  class AttributedToUsers {

    @Test
    @DisplayName("given_attributionOfUsers_should_stampAUserEventWithTheWriteTenant")
    void given_attributionOfUsers_should_stampAUserEventWithTheWriteTenant() {
      // Arrange
      BaseEvent.attributeRequestEventsTo(WRITE_TENANT, User.class);
      User user = savedUser();

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, user, mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
    }

    @Test
    @DisplayName("given_attributionOfUsersAndAScopeOfTwoTenants_should_stampAnAttributedEvent")
    void given_attributionOfUsersAndAScopeOfTwoTenants_should_stampAnAttributedEvent() {
      // Arrange
      inATransactionScopedTo(WRITE_TENANT + "," + OTHER_TENANT);
      BaseEvent.attributeRequestEventsTo(WRITE_TENANT, User.class);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
      assertThat(event.isTenantAttributed()).isTrue();
    }

    @Test
    @DisplayName("given_attributionOfUsersAndAScopeOfNoTenant_should_stampAnAttributedEvent")
    void given_attributionOfUsersAndAScopeOfNoTenant_should_stampAnAttributedEvent() {
      // Arrange: a public route with no tenant in its path, which declares the tenant of the row
      inATransactionScopedTo("");
      BaseEvent.attributeRequestEventsTo(WRITE_TENANT, User.class);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
      assertThat(event.isTenantAttributed()).isTrue();
    }

    @Test
    @DisplayName(
        "given_attributionOfUsersAndAScopePinningAnotherTenant_should_stampTheDeclaredTenant")
    void given_attributionOfUsersAndAScopePinningAnotherTenant_should_stampTheDeclaredTenant() {
      // Arrange
      inATransactionScopedTo(OTHER_TENANT);
      BaseEvent.attributeRequestEventsTo(WRITE_TENANT, User.class);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
    }

    @Test
    @DisplayName("given_attributionOfUsers_should_leaveTheEventOfAnotherEntityOnItsOwnTenant")
    void given_attributionOfUsers_should_leaveTheEventOfAnotherEntityOnItsOwnTenant() {
      // Arrange
      BaseEvent.attributeRequestEventsTo(WRITE_TENANT, User.class);
      Tag tag = TagFixture.getTagWithText("later-entity");

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, tag, mapper);

      // Assert: the tenant column of the row, not the tenant declared for users
      assertThat(event.getTenantId()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
      assertThat(event.isTenantAttributed()).isTrue();
    }
  }

  @Nested
  @DisplayName("After a request declared the scope its roles were read in")
  class DeclaredScope {

    @Test
    @DisplayName("given_aScopeOfNoTenant_should_stampAUserEventWithNoTenant")
    void given_aScopeOfNoTenant_should_stampAUserEventWithNoTenant() {
      // Arrange
      BaseEvent.attributeRequestEventsToOneOf(List.of(), User.class);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isNull();
    }

    @Test
    @DisplayName("given_noPinnedTenantAndTheDefaultTenantDeclared_should_stampTheDefaultTenant")
    void given_noPinnedTenantAndTheDefaultTenantDeclared_should_stampTheDefaultTenant() {
      // Arrange: a declared tenant sorts before the default one, and the thread carries another
      BaseEvent.attributeRequestEventsToOneOf(
          List.of(WRITE_TENANT, Tenant.DEFAULT_TENANT_UUID, EARLIER_TENANT), User.class);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
    }

    @Test
    @DisplayName("given_noPinnedTenantAndNoDefaultTenantDeclared_should_stampTheFirstDeclared")
    void given_noPinnedTenantAndNoDefaultTenantDeclared_should_stampTheFirstDeclared() {
      // Arrange: the thread carries one of the declared tenants, which plays no part
      BaseEvent.attributeRequestEventsToOneOf(
          List.of(WRITE_TENANT, AMBIENT_TENANT, EARLIER_TENANT), User.class);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert: the first of the declared tenants in the order of their ids
      assertThat(event.getTenantId()).isEqualTo(EARLIER_TENANT);
    }

    @Test
    @DisplayName("given_aScopeHoldingThePinnedTenant_should_stampAUserEventWithThePinnedTenant")
    void given_aScopeHoldingThePinnedTenant_should_stampAUserEventWithThePinnedTenant() {
      // Arrange: the first of the declared tenants in the order of their ids is not the pinned one
      inATransactionScopedTo(WRITE_TENANT);
      BaseEvent.attributeRequestEventsToOneOf(List.of(WRITE_TENANT, OTHER_TENANT), User.class);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
    }

    @Test
    @DisplayName("given_noTenantDeclared_should_stampAUserEventWithNoTenant")
    void given_noTenantDeclared_should_stampAUserEventWithNoTenant() {
      // Arrange
      BaseEvent.attributeRequestEventsTo(null, User.class);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isNull();
      assertThat(event.isTenantAttributed()).isFalse();
    }
  }

  @Nested
  @DisplayName("Without an attribution")
  class NotAttributed {

    @Test
    @DisplayName("given_aScopePinningOneTenant_should_stampAnEventWithThatTenant")
    void given_aScopePinningOneTenant_should_stampAnEventWithThatTenant() {
      // Arrange: the scope of the header route, the ambient tenant left at another one
      inATransactionScopedTo(WRITE_TENANT);
      Tag tag = TagFixture.getTagWithText("header-route");

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, tag, mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
      assertThat(event.isTenantAttributed()).isTrue();
    }

    @Test
    @DisplayName("given_aScopeOfTwoTenants_should_stampAnEventWithNoTenantAndMarkItUnattributed")
    void given_aScopeOfTwoTenants_should_stampAnEventWithNoTenantAndMarkItUnattributed() {
      // Arrange: the short route with no header, for a caller in two tenants
      inATransactionScopedTo(WRITE_TENANT + "," + OTHER_TENANT);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert: the event names no tenant, and says the request named none for its write
      assertThat(event.getTenantId()).isNull();
      assertThat(event.isTenantAttributed()).isFalse();
    }

    @Test
    @DisplayName(
        "given_aScopeOfTwoTenantsOffARequest_should_stampAnEventWithNoTenantAndMarkItUnattributed")
    void given_aScopeOfTwoTenantsOffARequest_should_stampNoTenantAndMarkItUnattributed() {
      // Arrange: a background transaction of several tenants
      RequestContextHolder.resetRequestAttributes();
      inATransactionScopedTo(WRITE_TENANT + "," + OTHER_TENANT);

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isNull();
      assertThat(event.isTenantAttributed()).isFalse();
    }

    @Test
    @DisplayName("given_aScopeOfOneTenantOffARequest_should_stampAnAttributedEventWithThatTenant")
    void given_aScopeOfOneTenantOffARequest_should_stampAnAttributedEventWithThatTenant() {
      // Arrange: a background transaction of one tenant
      RequestContextHolder.resetRequestAttributes();
      inATransactionScopedTo(WRITE_TENANT);
      Tag tag = TagFixture.getTagWithText("one-tenant-off-request");

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, tag, mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
      assertThat(event.isTenantAttributed()).isTrue();
    }

    @Test
    @DisplayName("given_aScopeOfNoTenant_should_stampAnEventWithNoTenantAndMarkItUnattributed")
    void given_aScopeOfNoTenant_should_stampNoTenantAndMarkItUnattributed() {
      // Arrange: a public route with no tenant in its path, for an anonymous caller
      inATransactionScopedTo("");

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isNull();
      assertThat(event.isTenantAttributed()).isFalse();
    }

    @Test
    @DisplayName(
        "given_aScopeOfNoTenantOffARequest_should_stampAnEventWithNoTenantAndMarkItUnattributed")
    void given_aScopeOfNoTenantOffARequest_should_stampNoTenantAndMarkItUnattributed() {
      // Arrange: a background entry with no tenant, processed with no scope
      RequestContextHolder.resetRequestAttributes();
      inATransactionScopedTo("");

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(event.getTenantId()).isNull();
      assertThat(event.isTenantAttributed()).isFalse();
    }

    @Test
    @DisplayName("given_aScopeOfNoTenantThenOne_should_stampAnAttributedEventWithThatTenant")
    void given_aScopeOfNoTenantThenOne_should_stampAnAttributedEventWithThatTenant() {
      // Arrange: the scope set to one tenant on a transaction that held none
      inATransactionScopedTo("");
      TransactionTenantScope.write(mock(EntityManager.class, RETURNS_DEEP_STUBS), WRITE_TENANT);
      Tag tag = TagFixture.getTagWithText("none-then-one");

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, tag, mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
      assertThat(event.isTenantAttributed()).isTrue();
    }

    @Test
    @DisplayName("given_aScopeOfOneTenantAfterTwo_should_stampAnAttributedEventWithThatTenant")
    void given_aScopeOfOneTenantAfterTwo_should_stampAnAttributedEventWithThatTenant() {
      // Arrange: the scope narrowed to one tenant on the same transaction
      inATransactionScopedTo(WRITE_TENANT + "," + OTHER_TENANT);
      TransactionTenantScope.write(mock(EntityManager.class, RETURNS_DEEP_STUBS), WRITE_TENANT);
      Tag tag = TagFixture.getTagWithText("narrowed");

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, tag, mapper);

      // Assert
      assertThat(event.getTenantId()).isEqualTo(WRITE_TENANT);
      assertThat(event.isTenantAttributed()).isTrue();
    }

    @Test
    @DisplayName("given_aScopeOfTwoTenants_should_stampARowOfATenantWithItsOwnTenant")
    void given_aScopeOfTwoTenants_should_stampARowOfATenantWithItsOwnTenant() {
      // Arrange: the short route with no header, for a caller in two tenants
      inATransactionScopedTo(WRITE_TENANT + "," + OTHER_TENANT);
      Tag tag = TagFixture.getTagWithText("two-tenants-row");

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, tag, mapper);

      // Assert: the thread carries another tenant, which plays no part
      assertThat(event.getTenantId()).isEqualTo(Tenant.DEFAULT_TENANT_UUID);
      assertThat(event.isTenantAttributed()).isTrue();
    }

    @Test
    @DisplayName("given_noScope_should_stampAnEventWithNoTenantAndMarkItUnattributed")
    void given_noScope_should_stampAnEventWithNoTenantAndMarkItUnattributed() {
      // Arrange
      User user = savedUser();

      // Act
      BaseEvent event = new BaseEvent(DATA_UPDATE, user, mapper);

      // Assert
      assertThat(event.getTenantId()).isNull();
      assertThat(event.isTenantAttributed()).isFalse();
    }

    @Test
    @DisplayName("given_requestWithoutSession_should_notCreateOne")
    void given_requestWithoutSession_should_notCreateOne() {
      // Act
      new BaseEvent(DATA_UPDATE, savedUser(), mapper);

      // Assert
      assertThat(request.getSession(false)).isNull();
    }
  }
}
