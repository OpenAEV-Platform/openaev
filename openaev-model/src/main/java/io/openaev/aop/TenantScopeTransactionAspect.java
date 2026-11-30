package io.openaev.aop;

import io.openaev.context.MarkingCtx;
import io.openaev.context.MarkingScopeSupplier;
import io.openaev.context.TransactionTenantScope;
import io.openaev.context.TxCtx;
import jakarta.persistence.EntityManager;
import jakarta.persistence.FlushModeType;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Writes the tenant scope into the transaction-local {@code app.current_tenants} setting at the
 * start of each {@code @Transactional} method, so {@code can_access_tenant} filters that
 * transaction against it.
 *
 * <p>The scope is taken from a {@link TxCtx} method parameter, never from an ambient thread-local:
 * for an HTTP request the binding resolves it and passes it as an argument; background work passes
 * it explicitly. This is the deliberate v2 correction over v1, where the scope lived on the thread
 * and was lost off it. A {@code @Transactional} method without a {@link TxCtx} parameter is not
 * tenant-scoped, so the setting is left untouched and the aspect stays inert until a method opts
 * in.
 *
 * <p>{@link io.openaev.context.TxCtx.Missing} writes an empty value, which denies every row
 * (fail-closed). The value is transaction-local ({@code set_config(..., true)}): it clears itself
 * when the transaction ends and cannot leak into the next one through a reused connection.
 *
 * <p>Correctness rests on this advice running <em>inside</em> the transaction, i.e. after it has
 * begun: a transaction-local setting written before BEGIN would land in a throwaway auto-commit and
 * never reach the method. The integration test pins this down for the propagations the application
 * actually uses (REQUIRED, REQUIRES_NEW, read-only).
 *
 * <p>It must equally run <em>before</em> the RBAC aspect, which is why the order is explicit rather
 * than {@code LOWEST_PRECEDENCE}. {@code AccessControlAspect} resolves a resource's parent by
 * loading the entity itself, inside this same transaction; tied on {@code LOWEST_PRECEDENCE} the
 * two advices had an undefined relative order, and when RBAC won the tie its read ran with no
 * scope. Rows of v2-scoped tables then failed {@code can_access_tenant} (fail-closed) and were
 * hydrated as null into the persistence context, which the controller happily served afterwards -
 * an authorized user silently reading a partial entity (e.g. {@code inject_type} coming back null
 * on an atomic testing).
 *
 * <p>Both scope dimensions are written here, together: {@code app.current_tenants} from the {@link
 * TxCtx} argument, and {@code app.current_markings} derived from the caller through {@link
 * MarkingScopeSupplier}. Tenant is passed because a caller legitimately chooses which of their
 * tenants to act in; clearance is derived because nobody chooses their own. Writing both in one
 * place is what keeps "a transaction's scope is set once" a single rule rather than two that have
 * to agree.
 *
 * <p>A {@code @Transactional} method that runs with no transaction ({@code SUPPORTS} or {@code
 * NOT_SUPPORTED} with none open) writes neither setting either: the settings are transaction-local,
 * so outside a transaction they would end with their own statement and reach no later one. The
 * queries that would write them also take a connection from the pool, which the session of the
 * request then holds until the request ends, beside the connection of any transaction the request
 * opens afterwards. A service method the endpoint calls opens the transaction and writes the scope
 * from the {@link TxCtx} the endpoint passes it.
 *
 * <p>⚠️ A {@code @Transactional} method with no {@link TxCtx} parameter writes <b>neither</b>
 * setting. For marking that means the transaction sees only <i>unmarked</i> rows of any
 * marking-active table — a partial, silent narrowing rather than an obvious empty result. Harmless
 * while no table is marking-active; it is the blast radius that activating one has to account for.
 *
 * <p>Within one transaction the scope is set once. A nested {@code @Transactional} method that
 * would <em>change</em> an already-set scope is refused (a programming error), while one that
 * repeats the same set of tenants is tolerated. A nested method that needs a different scope must
 * open a {@code REQUIRES_NEW} transaction.
 *
 * <p>A method carrying {@link PlatformWrite} also gets {@code app.platform_write} set to {@code
 * 'true'} while it runs, which is what lets a write reach a dual-scope table's platform row ({@code
 * tenant_id IS NULL}); every other transaction never touches that setting, so it reads as unset
 * (false) by default. The marker belongs to the method: Hibernate defers writes to the flush, so
 * the aspect flushes what is pending before it sets the marker (those writes were not made under
 * it) and again before it clears it (the method's own writes were), and a tenant method that called
 * a {@link PlatformWrite} method writes under no marker afterwards. A transaction that already
 * carries the marker, set explicitly for the whole transaction, keeps it. This only runs when a
 * {@link TxCtx} argument is also present, same as the tenant scope above: a {@code @Transactional}
 * method with no {@link TxCtx} parameter is untouched by this aspect entirely.
 */
@Aspect
@Component
@RequiredArgsConstructor
// Inside the transaction advisor (LP-4) so it runs as a @Before once the tx is open, and outside
// the RBAC aspect (LP) so the scope exists before the permission check reads anything.
@Order(Ordered.LOWEST_PRECEDENCE - 2)
public class TenantScopeTransactionAspect {

  private final EntityManager entityManager;

  /**
   * Optional so the aspect keeps working in contexts that do not wire the API layer (model tests,
   * and any slice without it). Absent means no marking scope is written at all, which leaves the
   * setting empty — see the class javadoc for what that implies once a table is marking-active.
   */
  private final ObjectProvider<MarkingScopeSupplier> markingScopeSupplier;

  @Around(
      "@annotation(org.springframework.transaction.annotation.Transactional) || "
          + "@annotation(jakarta.transaction.Transactional)")
  public Object applyScope(ProceedingJoinPoint joinPoint) throws Throwable {
    TxCtx ctx = findTxCtx(joinPoint.getArgs());
    if (ctx == null || !TransactionSynchronizationManager.isActualTransactionActive()) {
      return joinPoint.proceed();
    }
    String desired = ctx.toGuc();
    String current = currentScope();
    if (!current.isEmpty()) {
      // A scope is the set of tenants it grants, not its textual order, so compare as sets.
      if (!tenants(current).equals(tenants(desired))) {
        throw new IllegalStateException(
            ("Tenant scope '%s' is already set for this transaction; method '%s' tried to change it"
                    + " to '%s'. A nested @Transactional method must not redefine the scope; pass"
                    + " the same TxCtx or open a REQUIRES_NEW transaction.")
                .formatted(current, joinPoint.getSignature().toShortString(), desired));
      }
      // The scope is already set (a nested @Transactional call): still honour this method's own
      // PlatformWrite, since the outer method that opened the transaction may not carry it.
    } else {
      setScope(desired);
      setMarkingScope(markingScopeFor(ctx));
    }
    if (!isPlatformWrite(joinPoint) || platformWriteIsSet()) {
      return joinPoint.proceed();
    }
    return proceedAsPlatformWrite(joinPoint);
  }

  /**
   * Runs the method with the platform-write marker set, and clears it when the method is done. The
   * flushes on both sides keep each write under the marker it was made under, since Hibernate would
   * otherwise send them at the end of the transaction, after the marker is gone.
   */
  private Object proceedAsPlatformWrite(ProceedingJoinPoint joinPoint) throws Throwable {
    entityManager.flush();
    setPlatformWrite("true");
    Object result;
    try {
      result = joinPoint.proceed();
      entityManager.flush();
    } catch (Throwable failure) {
      clearPlatformWriteQuietly();
      throw failure;
    }
    setPlatformWrite("");
    return result;
  }

  /** Whether the advised method carries {@link PlatformWrite}. */
  private static boolean isPlatformWrite(JoinPoint joinPoint) {
    if (!(joinPoint.getSignature() instanceof MethodSignature signature)) {
      return false;
    }
    return AnnotatedElementUtils.hasAnnotation(signature.getMethod(), PlatformWrite.class);
  }

  /**
   * Derives the caller's clearance. Deliberately fail-closed on both the absent-supplier and the
   * absent-principal paths: an empty setting still admits unmarked rows, so the failure mode is a
   * narrower result set, never a wider one.
   */
  private String markingScopeFor(TxCtx ctx) {
    MarkingScopeSupplier supplier = markingScopeSupplier.getIfAvailable();
    if (supplier == null) {
      return MarkingCtx.none().toGuc();
    }
    return supplier.clearanceFor(ctx).toGuc();
  }

  private static Set<String> tenants(String guc) {
    return guc.isEmpty() ? Set.of() : new HashSet<>(Arrays.asList(guc.split(",")));
  }

  // The scope queries touch no table, so they must not trigger Hibernate's auto-flush (Hibernate 7
  // flushes the whole session before any native query): flushing here would write pending entity
  // changes before the scope they are inspected under is set, scoping those updates to no row.
  private String currentScope() {
    return (String)
        entityManager
            .createNativeQuery("SELECT coalesce(current_setting('app.current_tenants', true), '')")
            .setFlushMode(FlushModeType.COMMIT)
            .getSingleResult();
  }

  private void setScope(String scope) {
    TransactionTenantScope.write(entityManager, scope);
  }

  private void setMarkingScope(String scope) {
    entityManager
        .createNativeQuery("SELECT set_config('app.current_markings', :scope, true)")
        .setFlushMode(FlushModeType.COMMIT)
        .setParameter("scope", scope)
        .getSingleResult();
  }

  private boolean platformWriteIsSet() {
    return "true"
        .equals(
            entityManager
                .createNativeQuery(
                    "SELECT coalesce(current_setting('app.platform_write', true), '')")
                .setFlushMode(FlushModeType.COMMIT)
                .getSingleResult());
  }

  private void setPlatformWrite(String value) {
    entityManager
        .createNativeQuery("SELECT set_config('app.platform_write', :value, true)")
        .setFlushMode(FlushModeType.COMMIT)
        .setParameter("value", value)
        .getSingleResult();
  }

  /** The method failed, so its transaction is most likely unusable: the original failure wins. */
  private void clearPlatformWriteQuietly() {
    try {
      setPlatformWrite("");
    } catch (RuntimeException ignored) {
      // the transaction rolls back and takes the setting with it
    }
  }

  private static TxCtx findTxCtx(Object[] args) {
    if (args == null) {
      return null;
    }
    for (Object arg : args) {
      if (arg instanceof TxCtx ctx) {
        return ctx;
      }
    }
    return null;
  }
}
