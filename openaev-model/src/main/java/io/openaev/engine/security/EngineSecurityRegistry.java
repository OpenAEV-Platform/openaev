package io.openaev.engine.security;

import io.openaev.annotation.Indexable;
import io.openaev.database.model.Action;
import io.openaev.database.model.Grant.GRANT_RESOURCE_TYPE;
import io.openaev.database.model.ResourceType;
import io.openaev.engine.model.EsBase;
import io.openaev.engine.model.asset.EsAsset;
import io.openaev.engine.model.assetgroup.EsAssetGroup;
import io.openaev.engine.model.attackpattern.EsAttackPattern;
import io.openaev.engine.model.finding.EsFinding;
import io.openaev.engine.model.inject.EsInject;
import io.openaev.engine.model.injectexpectation.EsInjectExpectation;
import io.openaev.engine.model.scenario.EsScenario;
import io.openaev.engine.model.securitydomain.EsSecurityDomain;
import io.openaev.engine.model.securityplatform.EsSecurityPlatform;
import io.openaev.engine.model.simulation.EsSimulation;
import io.openaev.engine.model.snapshotobservation.EsAttackObservation;
import io.openaev.engine.model.snapshotobservation.EsVulnerabilityObservation;
import io.openaev.engine.model.tag.EsTag;
import io.openaev.engine.model.team.EsTeam;
import io.openaev.engine.model.vulnerableendpoint.EsVulnerableEndpoint;
import jakarta.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * How each indexed document type is secured: the capability needed to read it, how it links to a
 * grant-managed resource, and which of its fields reference an asset. It only describes the
 * documents; the decision (does this reader hold the capability, the grant, the clearance) is taken
 * by the resolver from the source of truth, never here.
 *
 * <p>Every indexed type must be listed: a type missing from the registry is unreadable by any
 * restricted reader (fail closed), and a test checks that every {@code Handler} model is present.
 */
public final class EngineSecurityRegistry {

  /** A capability check: reading this type requires the capability of this pair. */
  public record ResourceAccess(ResourceType resourceType, Action action) {}

  /** A field linking a document to a grant-managed resource of this type. */
  public record GrantKeyField(String field, GRANT_RESOURCE_TYPE grantResourceType) {}

  /**
   * The security description of one indexed type.
   *
   * @param requiredAccess capabilities all required to read the type; empty for an open type
   * @param grantBypass the capability that makes grants irrelevant for this type (e.g. {@code
   *     ACCESS_ASSESSMENT} through SIMULATION READ); {@code null} when the type is not
   *     grant-managed
   * @param grantKeys the fields linking a document to a granted resource, in precedence order: the
   *     first one set on a document names its parent resource, and only that resource's grant
   *     counts (a simulation's documents follow the simulation, never its scenario, as in the REST
   *     API); empty when the type is not grant-managed
   * @param assetFields the fields holding the id of the one asset the document is about: the
   *     document is hidden with that asset (like a parent link in {@code MarkingDerivedTables})
   * @param linkedAssetFields the fields linking the document to several assets: the document is
   *     hidden only when every one of them is hidden, and stays visible without the hidden ones
   *     otherwise (like link rows in {@code MarkingDerivedTables}: a finding needs one visible
   *     asset)
   * @param parentRequired whether a document with none of its grant keys set is only readable
   *     through the bypass. Otherwise it is linked to nothing grantable and not grant-filtered. A
   *     type sets it when its documents always have a parent resource but do not always name it: an
   *     observation keeps no atomic testing key, and loses its simulation key when the simulation
   *     is deleted (the observation survives it)
   */
  public record EntitySecurity(
      List<ResourceAccess> requiredAccess,
      @Nullable ResourceAccess grantBypass,
      List<GrantKeyField> grantKeys,
      List<String> assetFields,
      List<String> linkedAssetFields,
      boolean parentRequired) {

    /** A type no grant manages: readable with its capabilities alone. */
    static EntitySecurity open(List<ResourceAccess> requiredAccess, List<String> assetFields) {
      return new EntitySecurity(requiredAccess, null, List.of(), assetFields, List.of(), false);
    }

    /**
     * A type managed by grants: readable with {@code grantBypass}, else through a grant on the
     * parent resource its {@code grantKeys} name.
     */
    static EntitySecurity grantManaged(
        List<ResourceAccess> requiredAccess,
        ResourceAccess grantBypass,
        List<GrantKeyField> grantKeys,
        List<String> assetFields) {
      return new EntitySecurity(
          requiredAccess, grantBypass, grantKeys, assetFields, List.of(), false);
    }

    /** The same type, also linked to several assets through these fields. */
    EntitySecurity linkedToAssetsThrough(List<String> linkedAssetFields) {
      return new EntitySecurity(
          requiredAccess, grantBypass, grantKeys, assetFields, linkedAssetFields, parentRequired);
    }

    /** The same type, whose documents without a grant key are only readable through the bypass. */
    EntitySecurity requiringParent() {
      return new EntitySecurity(
          requiredAccess, grantBypass, grantKeys, assetFields, linkedAssetFields, true);
    }

    public boolean grantManaged() {
      return grantBypass != null;
    }
  }

  /**
   * Fields holding asset ids. Aggregations on them drop hidden assets, filters on them only see the
   * visible ones, and returned documents have hidden ids removed from them. Security platforms are
   * assets: an expectation or observation keeps the ids of the platforms that reported on it (and,
   * for an observation, of those that succeeded), and a hidden platform must not show there.
   */
  public static final Set<String> ASSET_REFERENCE_FIELDS =
      Set.of(
          "base_assets_side",
          "base_asset_side",
          "base_endpoint_side",
          "vulnerable_endpoint_id",
          "base_security_platforms_side",
          "base_security_platforms_succeeded_side",
          "base_security_platforms_failed_side",
          "attack_observation_platforms_succeeded");

  private static final ResourceAccess ASSESSMENT = access(ResourceType.SIMULATION, Action.READ);

  /**
   * The parent resource of an assessment document: its simulation, else its scenario. A scenario
   * grant never opens a simulation: the REST API only reads a simulation through a grant on that
   * simulation (copied from the scenario at creation, not inherited).
   */
  private static final List<GrantKeyField> ASSESSMENT_KEYS =
      List.of(
          new GrantKeyField("base_simulation_side", GRANT_RESOURCE_TYPE.SIMULATION),
          new GrantKeyField("base_scenario_side", GRANT_RESOURCE_TYPE.SCENARIO));

  private static final Map<String, EntitySecurity> ENTITIES = buildEntities();

  /**
   * Every field in which an indexed type holds the id of the one asset it is about: a document
   * holding a hidden asset there is excluded. Asset ids are unique, so the exclusion can apply to
   * every document.
   */
  public static final Set<String> ASSET_FIELDS =
      ENTITIES.values().stream()
          .flatMap(security -> security.assetFields().stream())
          .collect(Collectors.toUnmodifiableSet());

  /**
   * Every field linking an indexed type to several assets: a document is excluded only when all the
   * assets it holds there are hidden.
   */
  public static final Set<String> LINKED_ASSET_FIELDS =
      ENTITIES.values().stream()
          .flatMap(security -> security.linkedAssetFields().stream())
          .collect(Collectors.toUnmodifiableSet());

  /** The types whose documents without any grant key are only readable through the bypass. */
  public static final Set<String> PARENT_REQUIRED_ENTITIES =
      ENTITIES.entrySet().stream()
          .filter(entry -> entry.getValue().parentRequired())
          .map(Map.Entry::getKey)
          .collect(Collectors.toUnmodifiableSet());

  private EngineSecurityRegistry() {}

  private static Map<String, EntitySecurity> buildEntities() {
    Map<String, EntitySecurity> entities = new LinkedHashMap<>();
    // Inventory: the asset itself, and the security platforms stored in the same table.
    entities.put(
        index(EsAsset.class),
        EntitySecurity.open(List.of(access(ResourceType.ASSET, Action.READ)), List.of("base_id")));
    entities.put(
        index(EsSecurityPlatform.class),
        EntitySecurity.open(
            List.of(access(ResourceType.SECURITY_PLATFORM, Action.READ)), List.of("base_id")));
    entities.put(
        index(EsAssetGroup.class),
        EntitySecurity.open(List.of(access(ResourceType.ASSET_GROUP, Action.READ)), List.of()));
    // Open reference data (PermissionService RESOURCES_OPEN).
    entities.put(index(EsAttackPattern.class), EntitySecurity.open(List.of(), List.of()));
    entities.put(index(EsTag.class), EntitySecurity.open(List.of(), List.of()));
    entities.put(index(EsTeam.class), EntitySecurity.open(List.of(), List.of()));
    entities.put(index(EsSecurityDomain.class), EntitySecurity.open(List.of(), List.of()));
    // Assessment: scenarios, simulations and what their runs produce, managed by grants.
    entities.put(
        index(EsScenario.class),
        EntitySecurity.grantManaged(
            List.of(),
            access(ResourceType.SCENARIO, Action.READ),
            List.of(new GrantKeyField("base_id", GRANT_RESOURCE_TYPE.SCENARIO)),
            List.of()));
    entities.put(
        index(EsSimulation.class),
        EntitySecurity.grantManaged(
            List.of(),
            ASSESSMENT,
            List.of(new GrantKeyField("base_id", GRANT_RESOURCE_TYPE.SIMULATION)),
            List.of()));
    entities.put(
        index(EsInject.class),
        EntitySecurity.grantManaged(
            List.of(),
            ASSESSMENT,
            withAtomicTesting(new GrantKeyField("base_id", GRANT_RESOURCE_TYPE.ATOMIC_TESTING)),
            List.of()));
    entities.put(
        index(EsInjectExpectation.class),
        EntitySecurity.grantManaged(
            List.of(),
            ASSESSMENT,
            withAtomicTesting(
                new GrantKeyField("base_inject_side", GRANT_RESOURCE_TYPE.ATOMIC_TESTING)),
            List.of("base_asset_side")));
    entities.put(
        index(EsFinding.class),
        EntitySecurity.grantManaged(
                List.of(access(ResourceType.FINDING, Action.READ)),
                ASSESSMENT,
                withAtomicTesting(
                    new GrantKeyField("base_inject_side", GRANT_RESOURCE_TYPE.ATOMIC_TESTING)),
                List.of())
            // A finding can be on several endpoints: visible with one visible endpoint, as in SQL.
            .linkedToAssetsThrough(List.of("base_endpoint_side")));
    entities.put(
        index(EsVulnerableEndpoint.class),
        EntitySecurity.grantManaged(
            List.of(
                access(ResourceType.ASSET, Action.READ), access(ResourceType.FINDING, Action.READ)),
            ASSESSMENT,
            ASSESSMENT_KEYS,
            List.of("vulnerable_endpoint_id")));
    // Snapshot export (dev feature BULK_SNAPSHOT_EXPORT); its capability is SEARCH-only. An
    // observation without a simulation or scenario still comes from one (deleted since) or from an
    // atomic testing: only the bypass reads it.
    EntitySecurity observation =
        EntitySecurity.grantManaged(
                List.of(access(ResourceType.SNAPSHOT_OBSERVATION, Action.SEARCH)),
                ASSESSMENT,
                ASSESSMENT_KEYS,
                List.of("base_asset_side"))
            .requiringParent();
    entities.put(index(EsAttackObservation.class), observation);
    entities.put(index(EsVulnerabilityObservation.class), observation);
    return Map.copyOf(entities);
  }

  /** The security description of every indexed type, keyed by {@code base_entity}. */
  public static Map<String, EntitySecurity> entities() {
    return ENTITIES;
  }

  /** The security description of one type, or {@code null} when it is not registered. */
  @Nullable
  public static EntitySecurity get(String entity) {
    return ENTITIES.get(entity);
  }

  private static List<GrantKeyField> withAtomicTesting(GrantKeyField atomicTesting) {
    return List.of(ASSESSMENT_KEYS.get(0), ASSESSMENT_KEYS.get(1), atomicTesting);
  }

  private static ResourceAccess access(ResourceType resourceType, Action action) {
    return new ResourceAccess(resourceType, action);
  }

  private static String index(Class<? extends EsBase> model) {
    return model.getAnnotation(Indexable.class).index();
  }
}
