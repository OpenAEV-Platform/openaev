package io.openaev.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.Gson;
import io.openaev.utilstest.RabbitMQTestListener;
import jakarta.persistence.EntityManager;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.transaction.annotation.Transactional;

/**
 * The SQL functions of the frozen {@code TYPE:ORDER} levels the attack-path rows keep, run in
 * Postgres against definitions written in the test transaction. The type of the fixture holds a
 * colon, so the order is read after the last one.
 */
@SpringBootTest
@TestExecutionListeners(
    value = {RabbitMQTestListener.class},
    mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@Transactional
@DisplayName("Marking level functions")
class MarkingLevelFunctionsTest {

  private static final String TENANT = "2cffad3a-0001-4078-b0e2-ef74274022c3";
  private static final String OTHER_TENANT = "marking-level-functions-other-tenant";

  @Autowired private EntityManager entityManager;

  @BeforeEach
  void seedDefinitions() {
    definition("lvl-low", "LVL:X", 1);
    definition("lvl-mid", "LVL:X", 2);
    definition("lvl-top", "LVL:X", 3);
    definition("other-one", "OTHER", 1);
  }

  private void definition(String id, String type, int order) {
    definition(id, type, order, TENANT);
  }

  private void definition(String id, String type, int order, String tenantId) {
    entityManager
        .createNativeQuery(
            "INSERT INTO marking_definitions (marking_definition_id, marking_definition_type,"
                + " marking_definition_definition, marking_definition_color,"
                + " marking_definition_order, tenant_id) VALUES (?, ?, ?, '#000000', ?, ?)")
        .setParameter(1, id)
        .setParameter(2, type)
        .setParameter(3, id)
        .setParameter(4, order)
        .setParameter(5, tenantId)
        .executeUpdate();
  }

  private void holding(String... markingIds) {
    entityManager
        .createNativeQuery("SELECT set_config('app.current_markings', :scope, true)")
        .setParameter("scope", String.join(",", markingIds))
        .getSingleResult();
  }

  private boolean allowed(String tenantId, String... levels) {
    return Boolean.TRUE.equals(
        entityManager
            .createNativeQuery("SELECT is_marking_level_set_allowed(CAST(:levels AS text[]), :t)")
            .setParameter("levels", levels)
            .setParameter("t", tenantId)
            .getSingleResult());
  }

  private boolean covers(String[] holder, String[] required) {
    return Boolean.TRUE.equals(
        entityManager
            .createNativeQuery(
                "SELECT marking_level_set_covers(CAST(:holder AS text[]), CAST(:required AS"
                    + " text[]))")
            .setParameter("holder", holder)
            .setParameter("required", required)
            .getSingleResult());
  }

  @Nested
  @DisplayName("is_marking_level_set_allowed")
  class Allowed {

    @Test
    @DisplayName("an unmarked row is visible with no clearance")
    void given_noLevel_should_beVisible() {
      holding();
      assertThat(allowed(TENANT)).isTrue();
    }

    @Test
    @DisplayName("a level is covered by a held definition of its type and an order as high")
    void given_heldDefinition_should_coverTheLevelsUpToItsOrder() {
      holding("lvl-mid");
      assertThat(allowed(TENANT, "LVL:X:1")).isTrue();
      assertThat(allowed(TENANT, "LVL:X:2")).isTrue();
      assertThat(allowed(TENANT, "LVL:X:3")).isFalse();
    }

    @Test
    @DisplayName("every level of the row must be covered")
    void given_levelsOfTwoTypes_should_needBoth() {
      holding("lvl-top");
      assertThat(allowed(TENANT, "LVL:X:1", "OTHER:1")).isFalse();
      holding("lvl-top", "other-one");
      assertThat(allowed(TENANT, "LVL:X:1", "OTHER:1")).isTrue();
    }

    @Test
    @DisplayName("a level above every definition left of its type is covered by the highest one")
    void given_levelAboveTheHighestDefinition_should_beCoveredByIt() {
      holding("lvl-mid");
      assertThat(allowed(TENANT, "LVL:X:9")).isFalse();
      holding("lvl-top");
      assertThat(allowed(TENANT, "LVL:X:9")).isTrue();
    }

    @Test
    @DisplayName("a level of a type with no definition left in the row's tenant hides nothing")
    void given_typeWithNoDefinitionLeft_should_beVisible() {
      holding();
      assertThat(allowed(TENANT, "GONE:7")).isTrue();
      assertThat(allowed("another-tenant", "LVL:X:3"))
          .as("the definitions of another tenant do not count")
          .isTrue();
    }

    @Test
    @DisplayName("a definition held in another tenant does not cover the row's level")
    void given_higherClearanceInAnotherTenant_should_notCoverTheRow() {
      // Arrange: the same scale in a second tenant, where the reader holds only the lowest level
      entityManager
          .createNativeQuery(
              "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
                  + " VALUES (:id, :id, now(), now())")
          .setParameter("id", OTHER_TENANT)
          .executeUpdate();
      definition("other-low", "LVL:X", 1, OTHER_TENANT);
      definition("other-top", "LVL:X", 3, OTHER_TENANT);

      // Act: a clearance spanning both tenants, the top level in the first only
      holding("lvl-top", "other-low");

      // Assert
      assertThat(allowed(TENANT, "LVL:X:3")).as("the tenant where the top level is held").isTrue();
      assertThat(allowed(OTHER_TENANT, "LVL:X:3"))
          .as("the tenant where only the lowest level is held")
          .isFalse();
      assertThat(allowed(OTHER_TENANT, "LVL:X:1")).isTrue();
    }
  }

  @Nested
  @DisplayName("the read predicate of a table with levels")
  class ReadPredicate {

    private final String predicate =
        new MarkingDimension(
                new MarkedTables(
                    Map.of("results", new MarkedTable("results", MarkedTable.LEVEL_COLUMN))))
            .readPredicate("results", "r");

    private void inScope(String... tenantIds) {
      entityManager
          .createNativeQuery("SELECT set_config('app.current_tenants', :scope, true)")
          .setParameter("scope", String.join(",", tenantIds))
          .getSingleResult();
    }

    private List<String> levels(String function) {
      Object[] levels =
          (Object[]) entityManager.createNativeQuery("SELECT " + function + "()").getSingleResult();
      return Arrays.stream(levels).map(String::valueOf).toList();
    }

    private boolean visible(String... levels) {
      return visibleWithPaths(List.of(List.of(levels)));
    }

    private boolean visibleWithPaths(List<List<String>> paths) {
      return Boolean.TRUE.equals(
          entityManager
              .createNativeQuery(
                  "SELECT "
                      + predicate
                      + " FROM (SELECT CAST(:levels AS jsonb) AS marking_levels,"
                      + " CAST(:t AS text) AS tenant_id) r")
              .setParameter("levels", new Gson().toJson(paths))
              .setParameter("t", TENANT)
              .getSingleResult());
    }

    @Test
    @DisplayName("lists the levels of the scope the clearance covers, and those it does not")
    void given_clearance_should_splitTheLevelsOfTheScope() {
      // Arrange
      inScope(TENANT);
      holding("lvl-mid");

      // Act
      List<String> allowed = levels("marking_allowed_levels");
      List<String> denied = levels("marking_denied_levels");

      // Assert
      assertThat(allowed).contains("LVL:X:1", "LVL:X:2").doesNotContain("LVL:X:3", "OTHER:1");
      assertThat(denied).contains("LVL:X:3", "OTHER:1").doesNotContain("LVL:X:1", "LVL:X:2");
    }

    @Test
    @DisplayName("lists a level only when every tenant of the scope gives it the same answer")
    void given_tenantsThatDisagree_should_listTheLevelInNeither() {
      // Arrange: the other tenant has no LVL:X definition, so LVL:X:3 is visible there
      inScope(TENANT, "another-tenant");
      holding("lvl-mid");

      // Act
      List<String> allowed = levels("marking_allowed_levels");
      List<String> denied = levels("marking_denied_levels");

      // Assert
      assertThat(allowed).doesNotContain("LVL:X:3");
      assertThat(denied).doesNotContain("LVL:X:3");
    }

    @ParameterizedTest(name = "holding {0}")
    @CsvSource({"''", "lvl-mid"})
    @DisplayName("keeps an unmarked row, whose levels are NULL")
    void given_nullLevels_should_beVisible(String clearance) {
      // Arrange
      inScope(TENANT);
      holding(clearance.isEmpty() ? new String[0] : clearance.split(";"));

      // Act
      Object visible =
          entityManager
              .createNativeQuery(
                  "SELECT "
                      + predicate
                      + " FROM (SELECT CAST(NULL AS jsonb) AS marking_levels,"
                      + " CAST(:t AS text) AS tenant_id) r")
              .setParameter("t", TENANT)
              .getSingleResult();

      // Assert
      assertThat(visible).isEqualTo(true);
    }

    @ParameterizedTest(name = "{0} holding {1}")
    @CsvSource({
      "LVL:X:1, lvl-mid",
      "LVL:X:2, lvl-mid",
      "LVL:X:3, lvl-mid",
      "LVL:X:3, ''",
      "LVL:X:9, lvl-mid",
      "LVL:X:9, lvl-top",
      "GONE:7, ''",
      "LVL:X:1;OTHER:1, lvl-top",
      "LVL:X:1;OTHER:1, lvl-top;other-one",
      "LVL:X:1;GONE:7, lvl-mid",
      "LVL:X:3;GONE:7, lvl-mid",
    })
    @DisplayName("keeps exactly the rows is_marking_level_set_allowed keeps")
    void given_levelsAndClearance_should_matchTheReferenceFunction(
        String levels, String clearance) {
      // Arrange
      inScope(TENANT);
      holding(clearance.isEmpty() ? new String[0] : clearance.split(";"));
      String[] rowLevels = levels.isEmpty() ? new String[0] : levels.split(";");

      // Act
      boolean visible = visible(rowLevels);

      // Assert
      assertThat(visible).isEqualTo(allowed(TENANT, rowLevels));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"[]", "[[]]"})
    @DisplayName("hides a row whose marking holds no path or an empty one, never written")
    void given_emptyPathOrList_should_hideTheRow(String levels) {
      // Arrange
      inScope(TENANT);
      holding("lvl-top");

      // Act
      Object visible =
          entityManager
              .createNativeQuery(
                  "SELECT "
                      + predicate
                      + " FROM (SELECT CAST(:levels AS jsonb) AS marking_levels,"
                      + " CAST(:t AS text) AS tenant_id) r")
              .setParameter("levels", levels)
              .setParameter("t", TENANT)
              .getSingleResult();

      // Assert
      assertThat(visible).isEqualTo(false);
    }

    @Test
    @DisplayName("hides a row whose path contains blank elements, never written")
    void given_pathWithBlankElements_should_hideTheRow() {
      // Arrange
      inScope(TENANT);
      holding("lvl-top");

      // Act: a path with one level and one blank element
      Object visible =
          entityManager
              .createNativeQuery(
                  "SELECT "
                      + predicate
                      + " FROM (SELECT CAST(:levels AS jsonb) AS marking_levels,"
                      + " CAST(:t AS text) AS tenant_id) r")
              .setParameter("levels", "[[\"LVL:X:1\", \"\"]]")
              .setParameter("t", TENANT)
              .getSingleResult();

      // Assert
      assertThat(visible).isEqualTo(false);
    }

    @Test
    @DisplayName("keeps a row with several paths when the clearance covers one of them")
    void given_severalPaths_should_beVisibleWhenOneIsCovered() {
      // Arrange
      inScope(TENANT);
      holding("lvl-mid");

      // Act / Assert
      assertThat(visibleWithPaths(List.of(List.of("LVL:X:3"), List.of("LVL:X:1")))).isTrue();
      assertThat(visibleWithPaths(List.of(List.of("LVL:X:3"), List.of("OTHER:1")))).isFalse();
    }
  }

  @Nested
  @DisplayName("marking_level_paths_merge")
  class PathsMerge {

    @ParameterizedTest(name = "{0} + {1} = {2}")
    @CsvSource(
        delimiter = '|',
        value = {
          "[[\"TLP:4\"]] | [[\"TLP:2\"]] | [[\"TLP:2\"]]",
          "[[\"TLP:2\"]] | [[\"TLP:4\"]] | [[\"TLP:2\"]]",
          "[[\"TLP:4\"]] | [[\"PAP:1\"]] | [[\"PAP:1\"], [\"TLP:4\"]]",
          "[[\"TLP:4\"]] | [[\"PAP:1\", \"TLP:4\"]] | [[\"TLP:4\"]]",
          "[[\"PAP:1\"], [\"TLP:4\"]] | [[\"TLP:2\"]] | [[\"PAP:1\"], [\"TLP:2\"]]",
        })
    @DisplayName("replaces by a lower path, adds one of another type, ignores a higher one")
    void given_storedAndAddedPaths_should_mergeThem(String stored, String added, String merged) {
      assertThat(merge(stored, added)).isEqualTo(merged);
    }

    @Test
    @DisplayName("is unmarked when either side is")
    void given_unmarkedSide_should_beUnmarked() {
      assertThat(merge("[[\"TLP:4\"]]", null)).isNull();
      assertThat(merge(null, "[[\"TLP:4\"]]")).isNull();
    }

    private String merge(String stored, String added) {
      return (String)
          entityManager
              .createNativeQuery(
                  "SELECT CAST(marking_level_paths_merge(CAST(:stored AS jsonb),"
                      + " CAST(:added AS jsonb)) AS text)")
              .setParameter("stored", stored)
              .setParameter("added", added)
              .getSingleResult();
    }
  }

  @Nested
  @DisplayName("marking_level_set_covers")
  class Covers {

    @Test
    @DisplayName("a higher order of the same type covers a lower one, not the reverse")
    void given_sameType_should_compareTheOrders() {
      assertThat(covers(new String[] {"TLP:4"}, new String[] {"TLP:2"})).isTrue();
      assertThat(covers(new String[] {"TLP:2"}, new String[] {"TLP:4"})).isFalse();
      assertThat(covers(new String[] {"LVL:X:2"}, new String[] {"LVL:X:1"})).isTrue();
    }

    @Test
    @DisplayName("an unrelated type covers nothing, and anything covers no level")
    void given_otherTypeOrNoLevel_should_coverAccordingly() {
      assertThat(covers(new String[] {"TLP:4"}, new String[] {"PAP:1"})).isFalse();
      assertThat(covers(new String[] {"TLP:4"}, new String[] {})).isTrue();
      assertThat(covers(new String[] {}, new String[] {"TLP:1"})).isFalse();
    }
  }
}
