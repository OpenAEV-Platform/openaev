package io.openaev.context;

import jakarta.annotation.Nullable;
import jakarta.persistence.EntityManager;
import jakarta.persistence.FlushModeType;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The tenant scope of a transaction: the one place that writes {@code app.current_tenants}, and the
 * one tenant that write pins on the current transaction, for code that cannot run a query while the
 * session flushes (the entity events of a background write).
 *
 * <p>Two classes write through it, the transaction aspect and {@link TenantScopedTransaction};
 * {@code ScopeChannelSourceTripwireTest} pins that list. Writing and recording in one method means
 * every scope a transaction runs under is the scope it pins.
 */
public final class TransactionTenantScope {

  private TransactionTenantScope() {}

  /** Writes {@code scope} into the transaction-local tenant setting, then pins its tenant. */
  public static void write(EntityManager entityManager, String scope) {
    writeSetting(entityManager, scope);
    Pin.record(scope);
  }

  /**
   * The tenants of the scope last written on the current transaction, or null when no scope has
   * been written on it, or outside a transaction. Null and an empty set differ: the first is a
   * transaction that holds no scope, the second one whose scope names no tenant.
   */
  @Nullable
  static Set<String> writtenScope() {
    return TransactionSynchronizationManager.getResource(Pin.class) instanceof Pin pin
        ? pin.tenants
        : null;
  }

  /**
   * Writes {@code scope} into the setting and gives the pin the {@code written} tenants captured
   * from {@link #writtenScope()}, null for a transaction that held no scope: it then holds none.
   */
  static void restore(EntityManager entityManager, String scope, @Nullable Set<String> written) {
    writeSetting(entityManager, scope);
    if (TransactionSynchronizationManager.getResource(Pin.class) instanceof Pin pin) {
      pin.tenants = written;
    }
  }

  private static void writeSetting(EntityManager entityManager, String scope) {
    entityManager
        .createNativeQuery("SELECT set_config('app.current_tenants', :scope, true)")
        .setFlushMode(FlushModeType.COMMIT)
        .setParameter("scope", scope)
        .getSingleResult();
  }

  /**
   * The one tenant the scope last written on the current transaction holds. Empty outside a
   * transaction, before a scope is written on it, or when that scope holds no tenant or several.
   * Read without a query.
   */
  public static Optional<String> pinnedTenant() {
    return TransactionSynchronizationManager.getResource(Pin.class) instanceof Pin pin
        ? Optional.ofNullable(pin.tenants)
            .filter(tenants -> tenants.size() == 1)
            .flatMap(tenants -> tenants.stream().findFirst())
        : Optional.empty();
  }

  /**
   * Whether the scope last written on the current transaction holds more than one tenant. False
   * outside a transaction and before a scope is written on it. Read without a query.
   */
  public static boolean holdsSeveralTenants() {
    return TransactionSynchronizationManager.getResource(Pin.class) instanceof Pin pin
        && pin.tenants != null
        && pin.tenants.size() > 1;
  }

  /**
   * Whether the scope last written on the current transaction holds no tenant, the scope of a
   * request that names none. False outside a transaction and before a scope is written on it. Read
   * without a query.
   */
  public static boolean holdsNoTenant() {
    return TransactionSynchronizationManager.getResource(Pin.class) instanceof Pin pin
        && pin.tenants != null
        && pin.tenants.isEmpty();
  }

  private static final class Pin implements TransactionSynchronization {

    // Null when no scope is written on the transaction: a pin is created by a write, and restored
    // to null for a transaction that held none.
    @Nullable private Set<String> tenants;

    private Pin(Set<String> tenants) {
      this.tenants = tenants;
    }

    /**
     * Binds the pin to the current transaction, and to it only: a synchronization also runs around
     * a scope with no transaction ({@code NOT_SUPPORTED}, {@code SUPPORTS}), where the setting ends
     * with its own statement, so a pin recorded there would name a tenant no later statement runs
     * under.
     */
    private static void record(String scope) {
      if (!TransactionSynchronizationManager.isActualTransactionActive()) {
        return;
      }
      Set<String> tenants = tenantsOf(scope);
      if (TransactionSynchronizationManager.getResource(Pin.class) instanceof Pin bound) {
        bound.tenants = tenants;
        return;
      }
      Pin pin = new Pin(tenants);
      TransactionSynchronizationManager.bindResource(Pin.class, pin);
      TransactionSynchronizationManager.registerSynchronization(pin);
    }

    private static Set<String> tenantsOf(String scope) {
      return scope.isEmpty()
          ? Set.of()
          : Arrays.stream(scope.split(",")).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public void suspend() {
      TransactionSynchronizationManager.unbindResourceIfPossible(Pin.class);
    }

    @Override
    public void resume() {
      TransactionSynchronizationManager.unbindResourceIfPossible(Pin.class);
      TransactionSynchronizationManager.bindResource(Pin.class, this);
    }

    @Override
    public void afterCompletion(int status) {
      TransactionSynchronizationManager.unbindResourceIfPossible(Pin.class);
    }
  }
}
