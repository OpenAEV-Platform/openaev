package io.openaev.service.attackpath.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.MarkingPaths;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.attackpath.AttackPathFindingRepository;
import io.openaev.service.attackpath.AttackPathIds;
import io.openaev.service.attackpath.ingestion.AttackPathFindingWriter.FindingRow;
import io.openaev.service.attackpath.ingestion.AttackPathFindingWriter.Link;
import io.openaev.service.chaining.ChainingMarkings;
import io.openaev.utils.TenantIsolationTestHelper;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The batched snapshot inserts are idempotent. A finding row is deduped on its primary key, which
 * is a deterministic, injective encoding of its natural key (simulation, type, field, value,
 * endpoint_key; the value is hashed inside the id only when its raw encoding would overflow the
 * column), so re-copying the same finding always collides with itself; a link is deduped on its
 * composite key. What a replay does change is the row version, and only that: it is what lets a
 * re-discovered finding's new link reach a polling client. Read back through raw JDBC; not
 * {@code @Transactional} (the inserts are asserted after they commit).
 */
@WithMockUser(isAdmin = true)
@DisplayName("attack path: the batched snapshot inserts are idempotent")
class AttackPathFindingWriterTest extends IntegrationTest {

  private static final String SIM = "SIM-WRITER-IDEMPOTENT";
  // Frozen levels: TLP:RED and TLP:AMBER, and a level of an unrelated type.
  private static final String RED = "TLP:4";
  private static final String AMBER = "TLP:2";
  private static final String PAP = "PAP:3";

  @Autowired private AttackPathFindingWriter findingWriter;
  @Autowired private AttackPathFindingRepository findingRepository;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private TenantIsolationTestHelper tenantHelper;
  @Autowired private DataSource dataSource;

  private JdbcTemplate jdbc;
  private Tenant tenant;

  @BeforeEach
  void setUp() throws Exception {
    jdbc = new JdbcTemplate(dataSource);
    tenant = tenantHelper.createTenantWithCurrentUser("ap-writer-idem");
  }

  @AfterEach
  void cleanUp() {
    jdbc.update(
        "DELETE FROM attackpath_execution WHERE attackpath_execution_simulation_id = ?", SIM);
    jdbc.update("DELETE FROM attackpath_finding WHERE attackpath_finding_simulation_id = ?", SIM);
    tenantHelper.deleteCommittedTenants(tenant.getId());
  }

  @Test
  @DisplayName("a finding row is deduped on its id (a deterministic encoding of its natural key)")
  void findingInsertIsIdempotentOnItsId() {
    String id = AttackPathIds.findingRow(SIM, "cve", "text_field", "CVE-1", "asset-1");
    insertFinding(id, "cve", "text_field", "CVE-1", "asset-1");
    assertThat(findingCount()).isEqualTo(1);

    // Same batch again: the PK conflict is skipped.
    insertFinding(id, "cve", "text_field", "CVE-1", "asset-1");
    assertThat(findingCount()).isEqualTo(1);

    // The same natural key always resolves to the same id (a deterministic encoding of it), so a
    // re-copy collides with itself on the PK — no duplicate, the original row is kept.
    String sameId = AttackPathIds.findingRow(SIM, "cve", "text_field", "CVE-1", "asset-1");
    assertThat(sameId).isEqualTo(id);
    insertFinding(sameId, "cve", "text_field", "CVE-1", "asset-1");
    assertThat(findingCount()).isEqualTo(1);
    assertThat(theOnlyFindingId()).isEqualTo(id);
  }

  @Test
  @DisplayName("a re-copied finding keeps its identity but takes the new row version")
  void aRecopiedFindingIsRestamped() {
    String id = AttackPathIds.findingRow(SIM, "cve", "text_field", "CVE-2", "asset-1");
    insertFinding(id, "cve", "text_field", "CVE-2", "asset-1", 3L);

    // A later execution rediscovers the same value: no new row, but the row must carry the new
    // version. Otherwise the link that copy adds next is unreachable by every delta — the link is
    // only ever read through its finding row.
    insertFinding(id, "cve", "text_field", "CVE-2", "asset-1", 7L);

    assertThat(findingCount()).isEqualTo(1);
    assertThat(rowVersion(id)).isEqualTo(7L);
  }

  @Test
  @DisplayName("a link is deduped on its (execution, finding) composite key")
  void linkInsertIsIdempotent() {
    String findingId = AttackPathIds.findingRow(SIM, "cve", "text_field", "CVE-9", "asset-1");
    insertFinding(findingId, "cve", "text_field", "CVE-9", "asset-1");
    seedExecutionRow("exec-1");

    findingWriter.insertLinks(List.of(new Link("exec-1", findingId)));
    findingWriter.insertLinks(List.of(new Link("exec-1", findingId)));

    assertThat(linkCount("exec-1")).isEqualTo(1);
  }

  @Test
  @DisplayName("on a PK conflict, is_finding is never downgraded: a real finding wins")
  void isFindingIsNeverDowngradedOnConflict() {
    String id = AttackPathIds.findingRow(SIM, "port", "text_field", "22", "asset-1");
    // First seen as an output-only value...
    insertFinding(id, "port", "text_field", "22", "asset-1", 1L, false);
    assertThat(isFindingOf(id)).isFalse();

    // ...then re-copied as a real finding: the flag flips to true (true wins).
    insertFinding(id, "port", "text_field", "22", "asset-1", 2L, true);
    assertThat(findingCount()).isEqualTo(1);
    assertThat(isFindingOf(id)).isTrue();

    // A later output-only re-copy must NOT downgrade it back to false.
    insertFinding(id, "port", "text_field", "22", "asset-1", 3L, false);
    assertThat(isFindingOf(id)).isTrue();
  }

  @Test
  @DisplayName("a finding copied under a marking carries it; an unmarked one stays unmarked")
  void aMarkedFindingCarriesItsMarking() {
    String marked = AttackPathIds.findingRow(SIM, "port", "text_field", "445", "asset-1");
    String unmarked = AttackPathIds.findingRow(SIM, "port", "text_field", "80", "asset-1");

    insertCopy(marked, "445", RED);
    insertCopy(unmarked, "80");

    assertThat(markingOf(marked)).isEqualTo(paths(List.of(RED)));
    assertThat(markingOf(unmarked)).isNull();
  }

  @Test
  @DisplayName("a finding reached by a restricted path after an unrestricted one stays unmarked")
  void aFindingRediscoveredUnderAMarkingStaysUnmarked() {
    String id = AttackPathIds.findingRow(SIM, "port", "text_field", "445", "asset-1");
    insertCopy(id, "445");

    insertCopy(id, "445", RED);

    assertThat(markingOf(id)).isNull();
  }

  @Test
  @DisplayName("a finding reached by an unmarked path after a restricted one becomes unmarked")
  void anUnmarkedCopyLowersAMarking() {
    String id = AttackPathIds.findingRow(SIM, "port", "text_field", "445", "asset-1");
    insertCopy(id, "445", RED);

    insertCopy(id, "445");

    assertThat(markingOf(id)).isNull();
  }

  @Test
  @DisplayName(
      "a level of another type is added as a path, a higher one changes nothing, a lower one"
          + " replaces the path it is lower than")
  void aCopyMergesItsMarkingWithTheStoredOne() {
    String id = AttackPathIds.findingRow(SIM, "port", "text_field", "445", "asset-1");
    insertCopy(id, "445", RED);

    insertCopy(id, "445", PAP);
    assertThat(markingOf(id)).isEqualTo(paths(List.of(PAP), List.of(RED)));

    insertCopy(id, "445", PAP, RED);
    assertThat(markingOf(id)).isEqualTo(paths(List.of(PAP), List.of(RED)));

    insertCopy(id, "445", AMBER);
    assertThat(markingOf(id)).isEqualTo(paths(List.of(PAP), List.of(AMBER)));
  }

  @Test
  @DisplayName("a copy that does not track markings never touches the stored one")
  void anUntrackedCopyKeepsTheMarking() {
    String id = AttackPathIds.findingRow(SIM, "port", "text_field", "445", "asset-1");
    insertCopy(id, "445", RED);

    findingWriter.insertFindings(
        List.of(
            new FindingRow(
                id,
                tenant.getId(),
                SIM,
                "port",
                "text_field",
                "445",
                "asset-1",
                null,
                "asset-1",
                true)),
        1L);

    assertThat(markingOf(id)).isEqualTo(paths(List.of(RED)));
  }

  @Test
  @DisplayName(
      "a lower marking replaces the one of the findings of the execution only, and re-stamps them")
  void given_lowerMarkingOfAnExecution_should_lowerOnlyItsFindings() {
    // Arrange
    String linked = AttackPathIds.findingRow(SIM, "port", "text_field", "445", "asset-1");
    String other = AttackPathIds.findingRow(SIM, "port", "text_field", "22", "asset-1");
    insertCopy(linked, "445", RED);
    insertCopy(other, "22", RED);
    seedExecutionRow("exec-lowered");
    seedExecutionRow("exec-other");
    findingWriter.insertLinks(
        List.of(new Link("exec-lowered", linked), new Link("exec-other", other)));

    // Act
    merge("exec-lowered", tenant.getId(), AMBER, 5L);

    // Assert
    assertThat(markingOf(linked)).isEqualTo(paths(List.of(AMBER)));
    assertThat(rowVersion(linked)).isEqualTo(5L);
    assertThat(markingOf(other)).isEqualTo(paths(List.of(RED)));
    assertThat(rowVersion(other)).isEqualTo(1L);
  }

  @Test
  @DisplayName(
      "a wider marking never replaces the one of a linked finding, an incomparable one is added as"
          + " a path, and the finding is re-stamped")
  void given_widerOrIncomparableMarkingOfAnExecution_should_mergeItIntoItsFindings() {
    // Arrange
    String id = AttackPathIds.findingRow(SIM, "port", "text_field", "445", "asset-1");
    insertCopy(id, "445", AMBER);
    seedExecutionRow("exec-wider");
    findingWriter.insertLinks(List.of(new Link("exec-wider", id)));

    // Act
    merge("exec-wider", tenant.getId(), RED, 5L);
    merge("exec-wider", tenant.getId(), PAP, 6L);

    // Assert
    assertThat(markingOf(id)).isEqualTo(paths(List.of(PAP), List.of(AMBER)));
    assertThat(rowVersion(id)).isEqualTo(6L);
  }

  @Test
  @DisplayName(
      "a linked finding already lower keeps its marking but carries the link into the delta; one"
          + " of another tenant is untouched")
  void given_findingAlreadyLowerOrOfAnotherTenant_should_keepItsMarking() {
    // Arrange: an unmarked finding (held lower by another path) and a marked one
    String unmarked = AttackPathIds.findingRow(SIM, "port", "text_field", "445", "asset-1");
    String marked = AttackPathIds.findingRow(SIM, "port", "text_field", "22", "asset-1");
    insertCopy(unmarked, "445");
    insertCopy(marked, "22", RED);
    seedExecutionRow("exec-kept");
    findingWriter.insertLinks(
        List.of(new Link("exec-kept", unmarked), new Link("exec-kept", marked)));

    // Act
    merge("exec-kept", tenant.getId(), RED, 5L);
    merge("exec-kept", "another-tenant", AMBER, 6L);

    // Assert
    assertThat(markingOf(unmarked)).isNull();
    assertThat(rowVersion(unmarked)).isEqualTo(5L);
    assertThat(markingOf(marked)).isEqualTo(paths(List.of(RED)));
    assertThat(rowVersion(marked)).isEqualTo(5L);
  }

  @Test
  @DisplayName("a very long value inserts without overflowing the id, idempotently")
  void longValueInsertsAndIsIdempotent() {
    // ADR-004 lets arbitrarily long parsed outputs reach attackpath_finding. The value is hashed
    // inside the id, so the varchar(255) PK stays bounded and the value (text, un-indexed) is never
    // indexed — a 10 KB value must insert and dedup on the PK like any other.
    String longValue = "x".repeat(10_000);
    String id = AttackPathIds.findingRow(SIM, "output", "text_field", longValue, "asset-1");

    insertFinding(id, "output", "text_field", longValue, "asset-1");
    assertThat(findingCount()).isEqualTo(1);

    // Re-copied: same value -> same id, PK conflict skipped, no duplicate.
    insertFinding(id, "output", "text_field", longValue, "asset-1");
    assertThat(findingCount()).isEqualTo(1);
    assertThat(theOnlyFindingId()).isEqualTo(id);
  }

  @Test
  @DisplayName("the entity reads the level paths the writer stored, one list per path")
  void given_findingWithTwoPaths_should_loadThemThroughTheEntity() {
    // Arrange
    String id = AttackPathIds.findingRow(SIM, "port", "text_field", "443", "asset-1");
    findingWriter.insertFindings(
        List.of(
            new FindingRow(
                id,
                tenant.getId(),
                SIM,
                "port",
                "text_field",
                "443",
                "asset-1",
                null,
                "asset-1",
                true,
                paths(List.of(RED), List.of(AMBER, PAP)))),
        1L);

    // Act
    List<List<String>> loaded =
        tenantTx.execute(
            TxCtx.forTenant(tenant.getId()),
            () -> findingRepository.findById(id).orElseThrow().getMarkingLevels());

    // Assert
    assertThat(loaded).isEqualTo(paths(List.of(RED), List.of(AMBER, PAP)));
  }

  private void insertFinding(
      String id, String type, String field, String value, String endpointKey) {
    insertFinding(id, type, field, value, endpointKey, 1L);
  }

  private void insertFinding(
      String id, String type, String field, String value, String endpointKey, long rowVersion) {
    insertFinding(id, type, field, value, endpointKey, rowVersion, true);
  }

  private void insertFinding(
      String id,
      String type,
      String field,
      String value,
      String endpointKey,
      long rowVersion,
      boolean isFinding) {
    findingWriter.insertFindings(
        List.of(
            new FindingRow(
                id,
                tenant.getId(),
                SIM,
                type,
                field,
                value,
                endpointKey,
                null,
                endpointKey,
                isFinding)),
        rowVersion);
  }

  private void insertCopy(String id, String value, String... markingLevels) {
    findingWriter.insertFindings(
        List.of(
            new FindingRow(
                id,
                tenant.getId(),
                SIM,
                "port",
                "text_field",
                value,
                "asset-1",
                null,
                "asset-1",
                true,
                markingLevels.length == 0 ? List.of() : List.of(List.of(markingLevels)))),
        1L);
  }

  @SafeVarargs
  private static List<List<String>> paths(List<String>... paths) {
    return MarkingPaths.of(List.of(paths)).paths();
  }

  /** The level paths of a finding row, or null when it is unmarked. */
  private List<List<String>> markingOf(String findingId) {
    String json =
        jdbc.queryForObject(
            "SELECT CAST(marking_levels AS text) FROM attackpath_finding"
                + " WHERE attackpath_finding_id = ?",
            String.class,
            findingId);
    return json == null ? null : ChainingMarkings.fromJsonArray(json).paths();
  }

  private boolean isFindingOf(String findingId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT attackpath_finding_is_finding FROM attackpath_finding"
                + " WHERE attackpath_finding_id = ?",
            Boolean.class,
            findingId));
  }

  private long rowVersion(String findingId) {
    return jdbc.queryForObject(
        "SELECT attackpath_finding_row_version FROM attackpath_finding"
            + " WHERE attackpath_finding_id = ?",
        Long.class,
        findingId);
  }

  private void seedExecutionRow(String executionId) {
    jdbc.update(
        "INSERT INTO attackpath_execution (attackpath_execution_id, tenant_id,"
            + " attackpath_execution_simulation_id, attackpath_execution_source_kind,"
            + " attackpath_execution_target_kind, attackpath_execution_target_key,"
            + " attackpath_execution_executed_at)"
            + " VALUES (?, ?, ?, 'INJECTOR', 'ASSET', 'asset-1', now())",
        executionId,
        tenant.getId(),
        SIM);
  }

  private Integer findingCount() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM attackpath_finding WHERE attackpath_finding_simulation_id = ?",
        Integer.class,
        SIM);
  }

  private String theOnlyFindingId() {
    return jdbc.queryForObject(
        "SELECT attackpath_finding_id FROM attackpath_finding"
            + " WHERE attackpath_finding_simulation_id = ?",
        String.class,
        SIM);
  }

  private Integer linkCount(String executionId) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM attackpath_execution_finding WHERE execution_id = ?",
        Integer.class,
        executionId);
  }

  /** Merges in a transaction scoped to {@code tenantId}, as the chaining caller does. */
  private void merge(String executionId, String tenantId, String level, long rowVersion) {
    tenantTx.execute(
        TxCtx.forTenant(tenantId),
        () -> {
          findingRepository.mergeMarkingOfLinkedFindings(
              tenantId,
              new String[] {executionId},
              ChainingMarkings.levelsToJsonArray(List.of(List.of(level))),
              rowVersion);
        });
  }
}
