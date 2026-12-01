package io.openaev.architecture.fixture;

import io.openaev.config.RequireTenantSelector;
import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Team;
import io.openaev.database.model.Tenant;
import io.openaev.utils.CopyObjectListUtils;
import java.util.List;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * POST handlers in each shape the create handler rules must tell apart. The class is abstract so
 * that component scanning leaves it out of the application context of the integration tests.
 */
@RestController
public abstract class CreateHandlerTenantFixtures {

  private final TenantWriteScopeResolver writeScopeResolver = new TenantWriteScopeResolver();
  private final TenantWriteHelper helper = new TenantWriteHelper();
  private final TenantWriter writer = new TenantWriterImpl();

  @PostMapping
  @Transactional
  public Team resolvesAndStamps(TxCtx ctx) {
    Team team = new Team();
    team.setTenant(new Tenant(writeScopeResolver.tenantForWrite(ctx, null)));
    return team;
  }

  @PostMapping
  @Transactional
  public Team stampsTheDefaultTenant(TxCtx ctx) {
    Team team = new Team();
    team.setTenant(new Tenant("2cffad3a-0001-4078-b0e2-ef74274022c3"));
    return team;
  }

  @PostMapping
  @Transactional
  public Team resolvesInAHelper(TxCtx ctx) {
    Team team = new Team();
    team.setTenant(new Tenant(helper.resolve(ctx)));
    return team;
  }

  @PostMapping
  @Transactional
  public Team resolvesBehindAnInterface(TxCtx ctx) {
    return writer.write(ctx);
  }

  @PostMapping
  @Transactional
  public List<Team> resolvesInAMethodReference(TxCtx ctx) {
    return List.of(ctx).stream().map(helper::build).toList();
  }

  @PostMapping
  @Transactional
  public Object copiesAnOriginByReflection(TxCtx ctx, Team origin) {
    return CopyObjectListUtils.copyObjectWithoutId(origin, Team.class);
  }

  @PostMapping
  @Transactional
  public Team createsAndIsCatalogued(TxCtx ctx) {
    Team team = new Team();
    team.setTenant(new Tenant("parent"));
    return team;
  }

  @PostMapping
  @Transactional
  public boolean readsOnly(TxCtx ctx, Team team) {
    return team.getName() != null;
  }

  @PostMapping
  @Transactional
  public String isCataloguedAndCreatesNothing(TxCtx ctx) {
    return "nothing";
  }

  /** Not a POST: out of the rules' reach, which is a named blind spot. */
  @PutMapping
  @Transactional
  public Team putCreatesWithoutResolving(TxCtx ctx) {
    Team team = new Team();
    team.setTenant(new Tenant("2cffad3a-0001-4078-b0e2-ef74274022c3"));
    return team;
  }

  @GetMapping
  @Transactional
  public Team getCreatesWithoutResolving(TxCtx ctx) {
    return putCreatesWithoutResolving(ctx);
  }

  @PostMapping
  @Transactional
  public Team resolvesWithASelector(@RequireTenantSelector TxCtx ctx) {
    Team team = new Team();
    team.setTenant(new Tenant(writeScopeResolver.tenantForWrite(ctx, null)));
    return team;
  }

  @PostMapping
  @Transactional
  public Team resolvesWithASelectorByDesign(@RequireTenantSelector TxCtx ctx) {
    return resolvesAndStamps(ctx);
  }

  @PostMapping
  @Transactional
  public String selectorWithoutResolvingIsFine(@RequireTenantSelector TxCtx ctx) {
    return "read";
  }

  @PostMapping
  @Transactional
  public String selectorByDesignThatResolvesNothing(@RequireTenantSelector TxCtx ctx) {
    return "read";
  }

  @PostMapping
  @Transactional
  public String byDesignWithoutSelector(TxCtx ctx) {
    return String.valueOf(writeScopeResolver.tenantForWrite(ctx, null));
  }

  /** Resolves the write tenant on behalf of a handler. */
  public static class TenantWriteHelper {
    private final TenantWriteScopeResolver writeScopeResolver = new TenantWriteScopeResolver();

    public String resolve(TxCtx ctx) {
      return writeScopeResolver.tenantForWrite(ctx, null);
    }

    public Team build(TxCtx ctx) {
      Team team = new Team();
      team.setTenant(new Tenant(resolve(ctx)));
      return team;
    }
  }

  /** A seam whose implementation resolves the write tenant. */
  public interface TenantWriter {
    Team write(TxCtx ctx);
  }

  /** The implementation behind the seam. */
  public static class TenantWriterImpl implements TenantWriter {
    private final TenantWriteScopeResolver writeScopeResolver = new TenantWriteScopeResolver();

    @Override
    public Team write(TxCtx ctx) {
      Team team = new Team();
      team.setTenant(new Tenant(writeScopeResolver.tenantForWrite(ctx, null)));
      return team;
    }
  }
}
