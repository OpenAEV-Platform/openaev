package io.openaev.api.capabilities;

import io.openaev.database.model.Capability;
import io.openaev.database.model.CapabilityGroup;
import io.openaev.database.model.CapabilityScope;
import io.openaev.rest.settings.PreviewFeature;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Builds a tree of {@link CapabilityOutput} from the {@link Capability} enum. Every tree is
 * computed once at class loading, for each scope and each combination of preview gates.
 */
public final class CapabilityTreeBuilder {

  /**
   * Capabilities that exist only while their preview feature is on. A capability left visible while
   * its feature is off advertises the feature on the role screen and lets an admin grant a
   * permission whose endpoints answer 404.
   */
  private static final Map<Capability, PreviewFeature> FEATURE_GATES =
      Map.ofEntries(
          Map.entry(Capability.ACCESS_SNAPSHOT_OBSERVATION, PreviewFeature.BULK_SNAPSHOT_EXPORT),
          Map.entry(Capability.ACCESS_MARKING_DEFINITION, PreviewFeature.MARKING),
          Map.entry(Capability.MANAGE_MARKING_DEFINITION, PreviewFeature.MARKING),
          Map.entry(Capability.DELETE_MARKING_DEFINITION, PreviewFeature.MARKING),
          Map.entry(Capability.MANAGE_MARKING_ASSIGNMENT, PreviewFeature.MARKING),
          Map.entry(Capability.APPROVE_THREAT_ARSENALS, PreviewFeature.PAYLOAD_APPROVAL));

  private static final Set<PreviewFeature> ALL_GATES =
      Collections.unmodifiableSet(EnumSet.copyOf(FEATURE_GATES.values()));

  private record TreeKey(CapabilityScope scope, Set<PreviewFeature> enabledGates) {}

  /**
   * Every tree, built once at class loading: each scope ({@code null} = all scopes) for each subset
   * of the preview gates. A gate set is at most {@code 2^n} subsets, so the map is bounded.
   */
  private static final Map<TreeKey, List<CapabilityOutput>> TREES;

  static {
    List<PreviewFeature> gates = List.copyOf(ALL_GATES);
    List<CapabilityScope> scopes = new ArrayList<>(List.of(CapabilityScope.values()));
    scopes.add(null);

    Map<TreeKey, List<CapabilityOutput>> trees = new HashMap<>();
    for (int mask = 0; mask < 1 << gates.size(); mask++) {
      Set<PreviewFeature> enabled = EnumSet.noneOf(PreviewFeature.class);
      for (int i = 0; i < gates.size(); i++) {
        if ((mask & 1 << i) != 0) {
          enabled.add(gates.get(i));
        }
      }
      for (CapabilityScope scope : scopes) {
        trees.put(
            new TreeKey(scope, Set.copyOf(enabled)),
            Collections.unmodifiableList(computeTree(scope, enabled)));
      }
    }
    TREES = Map.copyOf(trees);
  }

  private CapabilityTreeBuilder() {}

  /** The preview features that gate at least one capability. */
  public static Set<PreviewFeature> featureGates() {
    return ALL_GATES;
  }

  /** Build the full capability tree (all scopes), every gate open. */
  public static List<CapabilityOutput> buildTree() {
    return buildTree(null, ALL_GATES);
  }

  /** Build the capability tree filtered by scope, every gate open. */
  public static List<CapabilityOutput> buildTree(CapabilityScope scope) {
    return buildTree(scope, ALL_GATES);
  }

  /**
   * Build the capability tree filtered by scope, hiding the capabilities whose preview feature is
   * absent from {@code enabledFeatures}.
   */
  public static List<CapabilityOutput> buildTree(
      CapabilityScope scope, Set<PreviewFeature> enabledFeatures) {
    Set<PreviewFeature> enabledGates =
        ALL_GATES.stream()
            .filter(enabledFeatures::contains)
            .collect(Collectors.toUnmodifiableSet());
    return TREES.get(new TreeKey(scope, enabledGates));
  }

  private static boolean isEnabled(Capability capability, Set<PreviewFeature> enabledFeatures) {
    PreviewFeature gate = FEATURE_GATES.get(capability);
    return gate == null || enabledFeatures.contains(gate);
  }

  /** Computes one tree; called for every key of {@link #TREES} at class loading. */
  private static List<CapabilityOutput> computeTree(
      CapabilityScope scope, Set<PreviewFeature> enabledFeatures) {
    // Group children by parent capability
    Map<Capability, List<Capability>> childrenByParent =
        Arrays.stream(Capability.values())
            .filter(c -> c.getParent() != null)
            .filter(c -> !c.isHidden())
            .filter(c -> isEnabled(c, enabledFeatures))
            .filter(c -> scope == null || c.getScopes().contains(scope))
            .collect(Collectors.groupingBy(Capability::getParent));

    // Roots are capabilities without parent
    List<Capability> roots =
        Arrays.stream(Capability.values())
            .filter(c -> c.getParent() == null)
            .filter(c -> !c.isHidden())
            .filter(c -> isEnabled(c, enabledFeatures))
            .filter(c -> scope == null || c.getScopes().contains(scope))
            // Stable sort on the group: keeps the CapabilityGroup declaration order between
            // groups, and the Capability declaration order inside a group.
            .sorted(Comparator.comparing(Capability::getGroup))
            .toList();

    // Group roots by CapabilityGroup, preserving CapabilityGroup declaration order
    Map<CapabilityGroup, List<Capability>> rootsByGroup = new LinkedHashMap<>();
    for (Capability root : roots) {
      rootsByGroup.computeIfAbsent(root.getGroup(), k -> new ArrayList<>()).add(root);
    }

    // Build category nodes wrapping root capabilities, BYPASS stands alone
    List<CapabilityOutput> result = new ArrayList<>();

    for (var entry : rootsByGroup.entrySet()) {
      CapabilityGroup group = entry.getKey();
      List<Capability> groupRoots = entry.getValue();

      if (group == CapabilityGroup.SUPERUSER) {
        // BYPASS is special: no category wrapper, directly checkable
        result.add(toNode(groupRoots.getFirst(), childrenByParent));
      } else {
        List<CapabilityOutput> children =
            groupRoots.stream().map(root -> toNode(root, childrenByParent)).toList();
        result.add(CapabilityMapper.toOutput(group, groupRoots, children));
      }
    }

    return result;
  }

  private static CapabilityOutput toNode(
      Capability cap, Map<Capability, List<Capability>> childrenByParent) {
    List<CapabilityOutput> children =
        childrenByParent.getOrDefault(cap, List.of()).stream()
            .map(child -> toNode(child, childrenByParent))
            .toList();

    return CapabilityMapper.toOutput(cap, children);
  }
}
