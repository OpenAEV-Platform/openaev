package io.openaev.service.finding;

import static io.openaev.database.audit.ModelBaseListener.DATA_PERSIST;
import static io.openaev.database.audit.ModelBaseListener.DATA_UPDATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.audit.BaseEvent;
import io.openaev.database.model.ContractOutputType;
import io.openaev.database.model.Finding;
import io.openaev.database.model.FindingObservation;
import io.openaev.database.model.Inject;
import io.openaev.database.model.InjectStatus;
import io.openaev.finding.identity.DetectedFinding;
import io.openaev.finding.identity.LocationIdentity;
import io.openaev.finding.identity.LocationIdentity.AssetLocation;
import io.openaev.finding.identity.LocationIdentity.UnknownLocation;
import io.openaev.finding.identity.LocationIdentity.UserLocation;
import io.openaev.rest.finding.FindingService;
import io.openaev.utils.mockUser.WithMockUser;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.concurrent.DelegatingSecurityContextExecutorService;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/**
 * Not {@code @Transactional}: the writer opens its own {@code REQUIRES_NEW} transaction, so the
 * seeded rows must be committed for it to see them. They are removed after each test.
 */
@WithMockUser(isAdmin = true)
@RecordApplicationEvents
@DisplayName("FindingRecordingService.recordFindingsByInject")
class FindingRecordingServiceTest extends IntegrationTest {

  private static final Instant MONDAY = Instant.parse("2026-11-02T09:00:00Z");
  private static final Instant TUESDAY = Instant.parse("2026-11-03T09:00:00Z");
  private static final Instant WEDNESDAY = Instant.parse("2026-11-04T09:00:00Z");
  private static final String CVE = "CVE-2024-1234";

  @Autowired private FindingRecordingService findingRecordingService;
  @Autowired private FindingService findingService;
  @Autowired private FindingOccurrenceService findingOccurrenceService;
  @Autowired private TenantScopedTransaction tenantTx;
  @Autowired private DataSource dataSource;
  @Autowired private ApplicationEvents applicationEvents;

  private JdbcTemplate jdbc;
  private String tenantId;
  private TxCtx ctx;
  private Inject mondayInject;
  private Inject tuesdayInject;
  private String assetA;
  private String assetB;
  private String userId;
  private String tagX;
  private String tagY;

  @BeforeEach
  void seed() {
    jdbc = new JdbcTemplate(dataSource);
    tenantId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
            + " VALUES (?, ?, now(), now())",
        tenantId,
        "record-detections-" + tenantId);
    ctx = TxCtx.forTenant(tenantId);
    mondayInject = seedInject(MONDAY);
    tuesdayInject = seedInject(TUESDAY);
    assetA = seedAsset();
    assetB = seedAsset();
    userId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO users (user_id, user_email, user_admin, user_status) VALUES (?, ?, false, 0)",
        userId,
        "record-detections-" + userId + "@openaev.io");
    jdbc.update("INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?)", userId, tenantId);
    tagX = seedTag();
    tagY = seedTag();
  }

  @AfterEach
  void sweep() {
    String ofTenant = " WHERE finding_id IN (SELECT finding_id FROM findings WHERE tenant_id = ?)";
    jdbc.update("DELETE FROM findings_tags" + ofTenant, tenantId);
    jdbc.update("DELETE FROM findings WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM tags WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM assets WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", userId);
    jdbc.update("DELETE FROM users WHERE user_id = ?", userId);
    jdbc.update("DELETE FROM injects WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM exercises WHERE tenant_id = ?", tenantId);
    jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", tenantId);
  }

  @Nested
  @DisplayName("When a finding is detected for the first time")
  class WhenDetectedForTheFirstTime {

    @Test
    @DisplayName("should create one finding at its location and its occurrence on the inject")
    void given_aNewDetection_should_createOneFindingAndItsOccurrence() {
      // -- ACT --
      Finding finding =
          record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA))).get(0);

      // -- ASSERT --
      String findingId = finding.getId();
      assertThat(countFindings()).isEqualTo(1);
      assertThat(locationKeyOf(findingId)).isEqualTo("asset:" + assetA);
      assertThat(
              jdbc.queryForObject(
                  "SELECT finding_value_hash FROM findings WHERE finding_id = ?",
                  String.class,
                  findingId))
          .isNotNull();
      assertThat(seenOf(findingId)).containsExactly(MONDAY, MONDAY);
      assertThat(countOccurrences(findingId)).isEqualTo(1);
      assertThat(occurrenceFieldOf(findingId, mondayInject)).isEqualTo("cve");
      assertThat(finding.getInjects())
          .extracting(Inject::getId)
          .containsExactly(mondayInject.getId());
      assertThat(finding.getFields()).containsExactly("cve");
    }

    @Test
    @DisplayName("should resolve a user and an unknown location to their own keys")
    void given_userAndUnknownLocations_should_resolveTheirKeys() {
      // -- ACT --
      List<Finding> recorded =
          record(
              mondayInject,
              detection(
                  ContractOutputType.Credentials,
                  "jdoe:secret",
                  "credentials",
                  "jdoe",
                  new UserLocation(userId)),
              detection(
                  ContractOutputType.Text, "some output", "text", null, UnknownLocation.INSTANCE));

      // -- ASSERT --
      assertThat(recorded)
          .extracting(finding -> locationKeyOf(finding.getId()))
          .containsExactlyInAnyOrder("user:" + userId, "unknown");
    }
  }

  @Nested
  @DisplayName("When the detected location is not one of the tenant's")
  class WhenTheLocationIsNotTheTenants {

    @Test
    @DisplayName("given a missing or a foreign asset, should keep the finding at no location")
    void given_aMissingOrAForeignAsset_should_keepTheFindingAtNoLocation() {
      // -- ARRANGE --
      String otherTenantId = UUID.randomUUID().toString();
      jdbc.update(
          "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
              + " VALUES (?, ?, now(), now())",
          otherTenantId,
          "record-detections-" + otherTenantId);
      String foreignAsset = seedAsset(otherTenantId);

      try {
        // -- ACT --
        List<Finding> recorded =
            record(
                mondayInject,
                cve(CVE, "cve", "OpenSSL", new AssetLocation(UUID.randomUUID().toString())),
                cve(CVE, "cve", "OpenSSL", new AssetLocation(foreignAsset)));

        // -- ASSERT --
        assertThat(recorded).hasSize(1);
        assertThat(locationKeyOf(recorded.get(0).getId())).isEqualTo("unknown");
      } finally {
        jdbc.update("DELETE FROM assets WHERE tenant_id = ?", otherTenantId);
        jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", otherTenantId);
      }
    }

    @Test
    @DisplayName("given a missing or a foreign user, should keep the finding at no location")
    void given_aMissingOrAForeignUser_should_keepTheFindingAtNoLocation() {
      // -- ARRANGE --
      String otherTenantId = UUID.randomUUID().toString();
      jdbc.update(
          "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
              + " VALUES (?, ?, now(), now())",
          otherTenantId,
          "record-detections-" + otherTenantId);
      String foreignUser = UUID.randomUUID().toString();
      jdbc.update(
          "INSERT INTO users (user_id, user_email, user_admin, user_status) VALUES (?, ?, false, 0)",
          foreignUser,
          "record-detections-" + foreignUser + "@openaev.io");
      jdbc.update(
          "INSERT INTO users_tenants (user_id, tenant_id) VALUES (?, ?)",
          foreignUser,
          otherTenantId);

      try {
        // -- ACT --
        List<Finding> recorded =
            record(
                mondayInject,
                credentials(new UserLocation(UUID.randomUUID().toString())),
                credentials(new UserLocation(foreignUser)));

        // -- ASSERT --
        assertThat(recorded).hasSize(1);
        assertThat(locationKeyOf(recorded.get(0).getId())).isEqualTo("unknown");
      } finally {
        jdbc.update("DELETE FROM users_tenants WHERE user_id = ?", foreignUser);
        jdbc.update("DELETE FROM users WHERE user_id = ?", foreignUser);
        jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", otherTenantId);
      }
    }

    private DetectedFinding credentials(LocationIdentity location) {
      return detection(
          ContractOutputType.Credentials, "jdoe:secret", "credentials", "jdoe", location);
    }
  }

  @Nested
  @DisplayName("When a detected tag is not one of the tenant's")
  class WhenTheTagIsNotTheTenants {

    @Test
    @DisplayName("given a missing or a foreign tag, should record the finding without it")
    void given_aMissingOrAForeignTag_should_recordTheFindingWithoutIt() {
      // -- ARRANGE --
      String otherTenantId = UUID.randomUUID().toString();
      jdbc.update(
          "INSERT INTO tenants (tenant_id, tenant_name, tenant_created_at, tenant_updated_at)"
              + " VALUES (?, ?, now(), now())",
          otherTenantId,
          "record-detections-" + otherTenantId);
      String foreignTag = seedTag(otherTenantId);

      try {
        // -- ACT --
        List<Finding> recorded =
            record(
                mondayInject,
                cve(
                    CVE,
                    "cve",
                    "OpenSSL",
                    new AssetLocation(assetA),
                    tagX,
                    foreignTag,
                    UUID.randomUUID().toString()));

        // -- ASSERT --
        assertThat(recorded).hasSize(1);
        assertThat(
                jdbc.queryForList(
                    "SELECT tag_id FROM findings_tags WHERE finding_id = ?",
                    String.class,
                    recorded.get(0).getId()))
            .containsExactly(tagX);
      } finally {
        jdbc.update("DELETE FROM findings_tags WHERE tag_id = ?", foreignTag);
        jdbc.update("DELETE FROM tags WHERE tenant_id = ?", otherTenantId);
        jdbc.update("DELETE FROM tenants WHERE tenant_id = ?", otherTenantId);
      }
    }
  }

  @Nested
  @DisplayName("When a finding is detected again")
  class WhenDetectedAgain {

    @Test
    @DisplayName("by the same inject, should add nothing")
    void given_theSameInject_should_addNothing() {
      // -- ARRANGE --
      Finding first =
          record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA))).get(0);

      // -- ACT --
      Finding second =
          record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA))).get(0);

      // -- ASSERT --
      assertThat(second.getId()).isEqualTo(first.getId());
      assertThat(countOccurrences(first.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("by a later inject, should add an occurrence and move last seen")
    void given_aLaterInject_should_addAnOccurrenceAndMoveLastSeen() {
      // -- ARRANGE --
      Finding monday =
          record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA))).get(0);

      // -- ACT --
      Finding tuesday =
          record(tuesdayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA))).get(0);

      // -- ASSERT --
      assertThat(tuesday.getId()).isEqualTo(monday.getId());
      assertThat(countOccurrences(monday.getId())).isEqualTo(2);
      assertThat(seenOf(monday.getId())).containsExactly(MONDAY, TUESDAY);
    }

    @Test
    @DisplayName("by an earlier inject recorded late, should move first seen back")
    void given_anEarlierInjectRecordedLate_should_moveFirstSeenBack() {
      // -- ARRANGE --
      Finding tuesday =
          record(tuesdayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA))).get(0);

      // -- ACT --
      record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)));

      // -- ASSERT --
      assertThat(seenOf(tuesday.getId())).containsExactly(MONDAY, TUESDAY);
    }

    @Test
    @DisplayName("with a value written differently, should keep one finding and the latest value")
    void given_aValueWrittenDifferently_should_keepOneFindingAndTheLatestValue() {
      // -- ARRANGE --
      Finding monday =
          record(mondayInject, cve("cve-2024-1234", "cve", "old name", new AssetLocation(assetA)))
              .get(0);

      // -- ACT --
      Finding tuesday =
          record(tuesdayInject, cve(CVE, "cve", "new name", new AssetLocation(assetA))).get(0);

      // -- ASSERT --
      assertThat(tuesday.getId()).isEqualTo(monday.getId());
      assertThat(
              jdbc.queryForMap(
                  "SELECT finding_value, finding_name FROM findings WHERE finding_id = ?",
                  monday.getId()))
          .containsEntry("finding_value", CVE)
          .containsEntry("finding_name", "new name");
    }

    @Test
    @DisplayName("on another location, should create another finding")
    void given_anotherLocation_should_createAnotherFinding() {
      // -- ACT --
      List<Finding> recorded =
          record(
              mondayInject,
              cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)),
              cve(CVE, "cve", "OpenSSL", new AssetLocation(assetB)));

      // -- ASSERT --
      assertThat(recorded).extracting(Finding::getId).doesNotHaveDuplicates().hasSize(2);
      assertThat(countFindings()).isEqualTo(2);
    }
  }

  @Nested
  @DisplayName("When one batch repeats a finding")
  class WhenOneBatchRepeatsAFinding {

    @Test
    @DisplayName("should merge it: latest name, first field, tags added up")
    void given_aBatchRepeatingAFinding_should_mergeIt() {
      // -- ACT --
      List<Finding> recorded =
          record(
              mondayInject,
              cve(CVE, "cve", "first name", new AssetLocation(assetA), tagX),
              cve(CVE, "scan_cves", "latest name", new AssetLocation(assetA), tagY));

      // -- ASSERT --
      assertThat(recorded).hasSize(1);
      String findingId = recorded.get(0).getId();
      assertThat(countFindings()).isEqualTo(1);
      assertThat(
              jdbc.queryForObject(
                  "SELECT finding_name FROM findings WHERE finding_id = ?",
                  String.class,
                  findingId))
          .isEqualTo("latest name");
      assertThat(occurrenceFieldOf(findingId, mondayInject)).isEqualTo("cve");
      assertThat(
              jdbc.queryForList(
                  "SELECT tag_id FROM findings_tags WHERE finding_id = ?", String.class, findingId))
          .containsExactlyInAnyOrder(tagX, tagY);
    }
  }

  @Nested
  @DisplayName("When a passive lookup reports a finding (#10399)")
  class WhenAPassiveLookupReports {

    private final Instant crawledOnSaturday = Instant.parse("2026-10-31T00:00:00Z");

    @Test
    @DisplayName("should keep the source's observation time and mark the finding passive")
    void given_aPassiveLookup_should_keepTheSourceTimeAndMarkItPassive() {
      // -- ACT --
      Finding finding =
          record(tuesdayInject, passive(new AssetLocation(assetA), crawledOnSaturday)).get(0);

      // -- ASSERT --
      assertThat(seenOf(finding.getId())).containsExactly(crawledOnSaturday, crawledOnSaturday);
      assertThat(observationOf(finding.getId())).isEqualTo("PASSIVE");
      Map<String, Object> occurrence = occurrenceOf(finding.getId(), tuesdayInject);
      assertThat(((Timestamp) occurrence.get("finding_occurrence_date")).toInstant())
          .isEqualTo(TUESDAY);
      assertThat(((Timestamp) occurrence.get("finding_occurrence_observed_at")).toInstant())
          .isEqualTo(crawledOnSaturday);
      assertThat(occurrence.get("finding_occurrence_observation")).isEqualTo("PASSIVE");
      assertThat(locationKeyOf(finding.getId())).contains(assetA);
    }

    @Test
    @DisplayName("with the same stale time on a later lookup, should not move last seen")
    void given_aLaterLookupWithTheSameStaleTime_should_notMoveLastSeen() {
      // -- ARRANGE --
      Finding monday =
          record(mondayInject, passive(new AssetLocation(assetA), crawledOnSaturday)).get(0);

      // -- ACT --
      record(tuesdayInject, passive(new AssetLocation(assetA), crawledOnSaturday));

      // -- ASSERT --
      assertThat(seenOf(monday.getId())).containsExactly(crawledOnSaturday, crawledOnSaturday);
      assertThat(countOccurrences(monday.getId())).isEqualTo(2);
    }

    @Test
    @DisplayName("with a time later than the inject, should cap it at the inject's date")
    void given_aTimeLaterThanTheInject_should_capItAtTheInjectDate() {
      // -- ACT --
      Finding finding = record(mondayInject, passive(new AssetLocation(assetA), WEDNESDAY)).get(0);

      // -- ASSERT --
      assertThat(seenOf(finding.getId())).containsExactly(MONDAY, MONDAY);
    }

    @Test
    @DisplayName("then an active detection, should move last seen to its run and turn active")
    void given_anActiveDetectionAfterAPassiveOne_should_moveLastSeenAndTurnActive() {
      // -- ARRANGE --
      Finding passive =
          record(mondayInject, passive(new AssetLocation(assetA), crawledOnSaturday)).get(0);

      // -- ACT --
      record(tuesdayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)));

      // -- ASSERT --
      assertThat(seenOf(passive.getId())).containsExactly(crawledOnSaturday, TUESDAY);
      assertThat(observationOf(passive.getId())).isEqualTo("ACTIVE");
      assertThat(occurrenceOf(passive.getId(), tuesdayInject).get("finding_occurrence_observed_at"))
          .isNull();
    }

    @Test
    @DisplayName("without the new fields, should record an active finding at the inject's date")
    void given_noObservationFields_should_recordAsToday() {
      // -- ACT --
      Finding finding =
          record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA))).get(0);

      // -- ASSERT --
      assertThat(seenOf(finding.getId())).containsExactly(MONDAY, MONDAY);
      assertThat(observationOf(finding.getId())).isEqualTo("ACTIVE");
      assertThat(occurrenceOf(finding.getId(), mondayInject).get("finding_occurrence_observation"))
          .isEqualTo("ACTIVE");
    }

    private DetectedFinding passive(LocationIdentity location, Instant observedAt) {
      return cve(CVE, "cve", "OpenSSL", location).toBuilder()
          .observedAt(observedAt)
          .observation(FindingObservation.PASSIVE)
          .build();
    }
  }

  @Nested
  @DisplayName("When the scope names no single tenant")
  class WhenTheScopeNamesNoSingleTenant {

    @Test
    @DisplayName("should refuse the write, naming the inject")
    void given_noSingleTenantScope_should_refuseTheWrite() {
      // -- ACT & ASSERT --
      assertThatThrownBy(
              () ->
                  findingRecordingService.recordFindingsByInject(
                      TxCtx.missing(),
                      mondayInject,
                      List.of(cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)))))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(mondayInject.getId());
      assertThat(countFindings()).isZero();
    }
  }

  @Nested
  @DisplayName("Lifecycle events")
  class LifecycleEvents {

    @Test
    @DisplayName("should publish a create, then an update on each later detection, repeat included")
    void given_aNewThenRepeatedThenLaterDetection_should_publishCreateThenUpdates() {
      // -- ACT --
      String findingId =
          record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)))
              .get(0)
              .getId();
      record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)));
      record(tuesdayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)));

      // -- ASSERT --
      List<BaseEvent> events =
          applicationEvents.stream(BaseEvent.class)
              .filter(event -> event.getInstance() instanceof Finding)
              .toList();
      assertThat(events)
          .extracting(BaseEvent::getType)
          .containsExactly(DATA_PERSIST, DATA_UPDATE, DATA_UPDATE);
      assertThat(events).allMatch(event -> findingId.equals(event.getInstance().getId()));
    }

    @Test
    @DisplayName(
        "given a new occurrence leaving the seen dates as they are, should publish an update")
    void given_aNewOccurrenceLeavingTheSeenDatesAsTheyAre_should_publishAnUpdate() {
      // -- ARRANGE --
      Inject sameTimeInject = seedInject(MONDAY);
      String findingId =
          record(mondayInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)))
              .get(0)
              .getId();

      // -- ACT --
      record(sameTimeInject, cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA)));

      // -- ASSERT --
      assertThat(seenOf(findingId)).containsExactly(MONDAY, MONDAY);
      assertThat(countOccurrences(findingId)).isEqualTo(2);
      assertThat(
              applicationEvents.stream(BaseEvent.class)
                  .filter(event -> event.getInstance() instanceof Finding))
          .extracting(BaseEvent::getType)
          .containsExactly(DATA_PERSIST, DATA_UPDATE);
    }
  }

  @Nested
  @DisplayName("When two injects detect the same finding at once")
  class WhenTwoInjectsDetectAtOnce {

    @Test
    @DisplayName("should create one finding with two occurrences")
    void given_twoInjectsAtOnce_should_createOneFinding() throws Exception {
      // -- ARRANGE --
      CountDownLatch start = new CountDownLatch(1);
      ExecutorService pool =
          new DelegatingSecurityContextExecutorService(
              Executors.newFixedThreadPool(2), SecurityContextHolder.getContext());
      List<Future<List<Finding>>> results = new ArrayList<>();

      // -- ACT --
      try {
        for (Inject inject : List.of(mondayInject, tuesdayInject)) {
          results.add(
              pool.submit(
                  () -> {
                    start.await();
                    // Through FindingService: it retries the batch that loses the race
                    return findingService.recordFindingsByInject(
                        ctx,
                        inject,
                        List.of(cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA))));
                  }));
        }
        start.countDown();
        String first = results.get(0).get(30, TimeUnit.SECONDS).get(0).getId();
        String second = results.get(1).get(30, TimeUnit.SECONDS).get(0).getId();

        // -- ASSERT --
        assertThat(second).isEqualTo(first);
        assertThat(countFindings()).isEqualTo(1);
        assertThat(countOccurrences(first)).isEqualTo(2);
      } finally {
        pool.shutdownNow();
      }
    }

    @Test
    @DisplayName("given a newer batch refreshing the finding meanwhile, should keep its data")
    void given_aNewerBatchRefreshingTheFindingMeanwhile_should_keepItsData() throws Exception {
      // -- ARRANGE --
      String findingId =
          record(mondayInject, cve(CVE, "cve", "OpenSSL 1", new AssetLocation(assetA)))
              .get(0)
              .getId();
      ExecutorService pool =
          new DelegatingSecurityContextExecutorService(
              Executors.newSingleThreadExecutor(), SecurityContextHolder.getContext());

      try (Connection newerBatch = dataSource.getConnection()) {
        newerBatch.setAutoCommit(false);
        try (PreparedStatement lock =
            newerBatch.prepareStatement(
                "SELECT finding_id FROM findings WHERE finding_id = ? FOR UPDATE")) {
          lock.setString(1, findingId);
          lock.executeQuery();
        }

        // -- ACT --
        Future<List<Finding>> olderBatch =
            pool.submit(
                () ->
                    record(tuesdayInject, cve(CVE, "cve", "OpenSSL 2", new AssetLocation(assetA))));
        Awaitility.await()
            .atMost(30, TimeUnit.SECONDS)
            .until(
                () ->
                    count(
                            "SELECT count(*) FROM pg_stat_activity"
                                + " WHERE datname = current_database() AND wait_event_type = 'Lock'")
                        > 0);
        try (PreparedStatement refresh =
            newerBatch.prepareStatement(
                "UPDATE findings SET finding_last_seen = ?, finding_name = ? WHERE finding_id = ?")) {
          refresh.setTimestamp(1, Timestamp.from(WEDNESDAY));
          refresh.setString(2, "OpenSSL 3");
          refresh.setString(3, findingId);
          refresh.executeUpdate();
        }
        newerBatch.commit();
        olderBatch.get(30, TimeUnit.SECONDS);
      } finally {
        pool.shutdownNow();
      }

      // -- ASSERT --
      assertThat(seenOf(findingId)).containsExactly(MONDAY, WEDNESDAY);
      assertThat(
              jdbc.queryForObject(
                  "SELECT finding_name FROM findings WHERE finding_id = ?",
                  String.class,
                  findingId))
          .isEqualTo("OpenSSL 3");
      assertThat(countOccurrences(findingId)).isEqualTo(2);
    }
  }

  @Nested
  @DisplayName("When the simulation is reset")
  class WhenTheSimulationIsReset {

    private String simulationId;
    private String findingId;

    @BeforeEach
    void runThenReset() {
      simulationId = seedSimulation(mondayInject);
      findingId = record(mondayInject, openSsl()).get(0).getId();
    }

    @Test
    @DisplayName("should detach the finding from the simulation and keep its history")
    void given_aResetSimulation_should_detachTheFinding() {
      // -- ARRANGE --
      Instant recordedAt = updateDateOf(findingId);

      // -- ACT --
      reset();

      // -- ASSERT --
      assertThat(countOccurrences(findingId)).isEqualTo(1);
      assertThat(countOccurrencesOn(findingId, mondayInject)).isZero();
      assertThat(seenOf(findingId)).containsExactly(MONDAY, MONDAY);
      assertThat(updateDateOf(findingId)).as("re-feeds its document").isAfter(recordedAt);
    }

    @Test
    @DisplayName("should record the finding again on the next run")
    void given_aNewRunAfterReset_should_recordTheFindingAgain() {
      // -- ARRANGE --
      reset();

      // -- ACT --
      record(injectSentAt(mondayInject.getId(), WEDNESDAY), openSsl());

      // -- ASSERT --
      assertThat(countOccurrences(findingId)).isEqualTo(2);
      assertThat(countOccurrencesOn(findingId, mondayInject)).isEqualTo(1);
      assertThat(seenOf(findingId)).containsExactly(MONDAY, WEDNESDAY);
    }

    private void reset() {
      tenantTx.execute(ctx, () -> findingOccurrenceService.detachFromSimulation(simulationId));
    }

    private DetectedFinding openSsl() {
      return cve(CVE, "cve", "OpenSSL", new AssetLocation(assetA));
    }
  }

  @Nested
  @DisplayName("Statement count")
  class StatementCount {

    @Test
    @DisplayName("should not grow with the size of the batch")
    void given_aLargerBatch_should_issueTheSameNumberOfStatements() {
      // -- ARRANGE --
      record(
          tuesdayInject,
          detection(
              ContractOutputType.Text, "warm-up", "text", null, UnknownLocation.INSTANCE, tagX));

      // -- ACT --
      long oneDetection = fewestStatementsToRecord(1);
      long thirtyDetections = fewestStatementsToRecord(30);

      // -- ASSERT --
      assertThat(thirtyDetections).isEqualTo(oneDetection);
    }

    // Hibernate statistics are factory-wide: a statement another thread issues meanwhile (a
    // scheduled job of the shared test context, such as the session cleanup that now goes through
    // JPA) is counted too. Such noise only adds, so the fewest of a few runs is the cost of the
    // call
    // itself; a statement that grows with the batch is issued on every run and still fails.
    private long fewestStatementsToRecord(int size) {
      long fewest = Long.MAX_VALUE;
      for (int run = 0; run < 3; run++) {
        fewest = Math.min(fewest, statementsToRecord(size));
      }
      return fewest;
    }

    private long statementsToRecord(int size) {
      List<DetectedFinding> batch = new ArrayList<>();
      for (int i = 0; i < size; i++) {
        batch.add(
            detection(
                ContractOutputType.Text,
                "value-" + UUID.randomUUID(),
                "text",
                null,
                UnknownLocation.INSTANCE,
                tagX));
      }
      Statistics stats =
          entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
      stats.setStatisticsEnabled(true);
      stats.clear();
      findingRecordingService.recordFindingsByInject(ctx, mondayInject, batch);
      return stats.getPrepareStatementCount();
    }
  }

  // -- HELPERS --

  private List<Finding> record(Inject inject, DetectedFinding... detections) {
    return findingRecordingService.recordFindingsByInject(ctx, inject, List.of(detections));
  }

  private static DetectedFinding cve(
      String value, String field, String name, LocationIdentity location, String... tagIds) {
    return detection(ContractOutputType.CVE, value, field, name, location, tagIds);
  }

  private static DetectedFinding detection(
      ContractOutputType type,
      String value,
      String field,
      String name,
      LocationIdentity location,
      String... tagIds) {
    return DetectedFinding.builder()
        .type(type)
        .value(value)
        .field(field)
        .name(name)
        .location(location)
        .tagIds(Set.of(tagIds))
        .build();
  }

  private Inject seedInject(Instant sentAt) {
    String injectId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO injects (inject_id, inject_title, inject_created_at, inject_updated_at,"
            + " inject_depends_duration, inject_all_teams, inject_enabled, tenant_id)"
            + " VALUES (?, 'record detections inject', now(), now(), 0, false, true, ?)",
        injectId,
        tenantId);
    return injectSentAt(injectId, sentAt);
  }

  private static Inject injectSentAt(String injectId, Instant sentAt) {
    Inject inject = new Inject();
    inject.setId(injectId);
    InjectStatus status = new InjectStatus();
    status.setTrackingSentDate(sentAt);
    inject.setStatus(status);
    return inject;
  }

  private String seedSimulation(Inject inject) {
    String simulationId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO exercises (exercise_id, exercise_name, tenant_id) VALUES (?, ?, ?)",
        simulationId,
        "record detections simulation",
        tenantId);
    jdbc.update(
        "UPDATE injects SET inject_exercise = ? WHERE inject_id = ?", simulationId, inject.getId());
    return simulationId;
  }

  private String seedAsset() {
    return seedAsset(tenantId);
  }

  private String seedAsset(String assetTenantId) {
    String assetId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO assets (asset_id, asset_name, asset_type, asset_created_at, asset_updated_at,"
            + " tenant_id, asset_hostname, endpoint_platform, endpoint_arch)"
            + " VALUES (?, ?, 'Endpoint', now(), now(), ?, ?, 'Linux', 'x86_64')",
        assetId,
        "record-asset-" + assetId,
        assetTenantId,
        "record-asset-" + assetId);
    return assetId;
  }

  private String seedTag() {
    return seedTag(tenantId);
  }

  private String seedTag(String tagTenantId) {
    String tagId = UUID.randomUUID().toString();
    jdbc.update(
        "INSERT INTO tags (tag_id, tag_name, tenant_id) VALUES (?, ?, ?)",
        tagId,
        "record-tag-" + tagId,
        tagTenantId);
    return tagId;
  }

  private long countFindings() {
    return count("SELECT count(*) FROM findings WHERE tenant_id = ?", tenantId);
  }

  private long countOccurrences(String findingId) {
    return count(
        "SELECT count(*) FROM finding_occurrences WHERE finding_occurrence_finding_id = ?",
        findingId);
  }

  private long countOccurrencesOn(String findingId, Inject inject) {
    return count(
        "SELECT count(*) FROM finding_occurrences WHERE finding_occurrence_finding_id = ?"
            + " AND finding_occurrence_inject_id = ?",
        findingId,
        inject.getId());
  }

  private Instant updateDateOf(String findingId) {
    return jdbc.queryForObject(
            "SELECT finding_updated_at FROM findings WHERE finding_id = ?",
            Timestamp.class,
            findingId)
        .toInstant();
  }

  private String occurrenceFieldOf(String findingId, Inject inject) {
    return jdbc.queryForObject(
        "SELECT finding_occurrence_field FROM finding_occurrences"
            + " WHERE finding_occurrence_finding_id = ? AND finding_occurrence_inject_id = ?",
        String.class,
        findingId,
        inject.getId());
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private String locationKeyOf(String findingId) {
    return jdbc.queryForObject(
        "SELECT l.finding_location_key FROM findings f"
            + " JOIN finding_locations l ON l.finding_location_id = f.finding_location_id"
            + " WHERE f.finding_id = ?",
        String.class,
        findingId);
  }

  private String observationOf(String findingId) {
    return jdbc.queryForObject(
        "SELECT finding_observation FROM findings WHERE finding_id = ?", String.class, findingId);
  }

  private Map<String, Object> occurrenceOf(String findingId, Inject inject) {
    return jdbc.queryForMap(
        "SELECT finding_occurrence_date, finding_occurrence_observed_at,"
            + " finding_occurrence_observation FROM finding_occurrences"
            + " WHERE finding_occurrence_finding_id = ? AND finding_occurrence_inject_id = ?",
        findingId,
        inject.getId());
  }

  /** First seen, then last seen. */
  private List<Instant> seenOf(String findingId) {
    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT finding_first_seen, finding_last_seen FROM findings WHERE finding_id = ?",
            findingId);
    return List.of(
        ((Timestamp) row.get("finding_first_seen")).toInstant(),
        ((Timestamp) row.get("finding_last_seen")).toInstant());
  }
}
