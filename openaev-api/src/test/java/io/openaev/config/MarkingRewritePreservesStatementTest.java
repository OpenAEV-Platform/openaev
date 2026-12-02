package io.openaev.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins what the marking rewrite does to the statement it wraps: it adds its predicate, and leaves
 * the statement's own conditions and bind placeholders as they are. The tenant dimension is given
 * no table here, so the marking dimension is the only rewrite in play, as on a table the tenant
 * dimension does not gate.
 *
 * <p>The marking predicate carries its clearance in a session setting and adds no {@code ?}. A
 * predicate that added one would shift every later placeholder (the wrap is inserted in the FROM,
 * which precedes the WHERE) and break positional binding. Every case below therefore asserts the
 * placeholder count is preserved.
 *
 * <p>The inspector is hand-built with a {@code documents} entry marking-active: it does not read
 * the gated tenant tables nor {@code openaev.marking.active-tables} from {@code
 * application.properties}, so it describes the rewrite and not the configuration of {@code
 * documents}.
 */
@DisplayName("Marking rewrite preserves the statement's own conditions and placeholders")
class MarkingRewritePreservesStatementTest {

  /** The tenant dimension gates no table, so only the marking dimension rewrites. */
  private final ScopeStatementInspector inspector =
      new ScopeStatementInspector(
          List.of(
              new TenantDimension(new TenantTables(Set.of(), Set.of())),
              new MarkingDimension(
                  new MarkedTables(Map.of("documents", new MarkedTable("documents"))))));

  private static long placeholders(String sql) {
    return sql.chars().filter(c -> c == '?').count();
  }

  /** Rewrites, asserts the placeholder count is untouched, and returns the flattened SQL. */
  private String rewrite(String sql) {
    String out = inspector.inspect(sql);
    assertEquals(
        placeholders(sql),
        placeholders(out),
        "the rewrite must not change the placeholder count, or positional binding breaks: " + out);
    return out.replaceAll("\\s+", " ").trim();
  }

  private static final String MARKING_PREDICATE = "is_marking_set_allowed(d.marking_ids)";

  @Test
  @DisplayName("no tenant predicate is emitted for a table the tenant dimension does not gate")
  void noTenantPredicateOnAnUngatedTable() {
    String out = rewrite("SELECT d.doc_id FROM documents d WHERE d.tenant_id = ?");
    assertTrue(!out.contains("can_access_tenant"), out);
  }

  @Test
  @DisplayName("the statement's own condition is preserved verbatim next to the marking predicate")
  void ownConditionIsKept() {
    String out =
        rewrite("SELECT d.doc_id, d.name FROM documents d WHERE d.tenant_id = ? AND d.name = ?");
    // The primary table is narrowed into the existing WHERE (not wrapped): the own condition and
    // the marking predicate are ANDed together, both apply.
    assertTrue(out.contains("WHERE (d.tenant_id = ? AND d.name = ?)"), out);
    assertTrue(out.endsWith("AND (" + MARKING_PREDICATE + ")"), out);
  }

  @Test
  @DisplayName(
      "the primary table is narrowed in place, so tenant_id resolves against the base table")
  void tenantColumnResolvesAgainstTheBaseTable() {
    // The primary table is narrowed into the WHERE: the own condition and the marking predicate are
    // ANDed together in place, so a reference to tenant_id resolves against the base table.
    String out = rewrite("SELECT d.doc_id FROM documents d WHERE d.tenant_id = ?");
    assertTrue(out.contains("WHERE (d.tenant_id = ?) AND (" + MARKING_PREDICATE + ")"), out);
  }

  @Test
  @DisplayName("an OR condition of the statement is parenthesised before the marking predicate")
  void orConditionIsParenthesised() {
    String out =
        rewrite(
            "SELECT d.doc_id FROM documents d"
                + " WHERE (d.tenant_id = ? OR d.tenant_id IS NULL) AND d.name = ?");
    assertTrue(
        out.endsWith(
            "WHERE ((d.tenant_id = ? OR d.tenant_id IS NULL) AND d.name = ?) AND ("
                + MARKING_PREDICATE
                + ")"),
        out);
  }

  @Test
  @DisplayName("a joined table that is not marked is left untouched")
  void joinedTableThatIsNotMarkedIsUntouched() {
    String out =
        rewrite(
            "SELECT d.doc_id FROM documents d JOIN tags t ON t.doc_id = d.doc_id"
                + " WHERE d.tenant_id = ? AND t.label = ?");
    // documents is the primary table, narrowed into the WHERE; tags is not covered by any
    // dimension, so the join stays untouched.
    assertTrue(
        out.contains("WHERE (d.tenant_id = ? AND t.label = ?) AND (" + MARKING_PREDICATE + ")"),
        out);
    assertTrue(out.contains("JOIN tags t ON t.doc_id = d.doc_id"), out);
  }

  @Test
  @DisplayName("a bulk UPDATE is marking-guarded")
  void bulkUpdateIsGuarded() {
    String out = rewrite("UPDATE documents SET name = ? WHERE tenant_id = ? AND doc_id = ?");
    assertTrue(out.contains("(tenant_id = ? AND doc_id = ?)"), out);
    assertTrue(out.contains("is_marking_set_allowed(documents.marking_ids)"), out);
  }

  @Test
  @DisplayName("a plain INSERT is untouched, so the write names its own tenant")
  void insertIsUntouched() {
    String sql = "INSERT INTO documents (doc_id, tenant_id, name) VALUES (?, ?, ?)";
    // MarkingDimension declares no write attribution column, so it adds no INSERT validation.
    assertEquals(sql, inspector.inspect(sql));
  }

  @Test
  @DisplayName("reading the marking column is filtered by the same predicate as the row")
  void markingColumnCannotBeReadAroundTheFilter() {
    // Retires the join-table gap: with the markings held on the marked row there is no second
    // relation to query, so "which markings does this invisible row carry?" is not expressible.
    String out = rewrite("SELECT d.marking_ids FROM documents d WHERE d.doc_id = ?");
    assertTrue(out.contains(MARKING_PREDICATE), out);
  }
}
