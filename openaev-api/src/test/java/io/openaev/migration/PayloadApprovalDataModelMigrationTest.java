package io.openaev.migration;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static io.openaev.migration.MigrationTestHelper.contextOn;
import static io.openaev.migration.MigrationTestHelper.withConnection;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import io.openaev.utils.mockUser.WithMockUser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Migration V6_20261230120000000: payload approval data model")
class PayloadApprovalDataModelMigrationTest extends IntegrationTest {

  @Autowired private V6_20261230120000000__Add_payload_approval_data_model migration;

  private String newIdentity(String repository) {
    String id = UUID.randomUUID().toString();
    execute(
        "INSERT INTO payload_identities (payload_identity_id, tenant_id, payload_source,"
            + " payload_identity_repository) VALUES ('%s', '%s', 'COMMUNITY', %s)",
        id, DEFAULT_TENANT_UUID, repository == null ? "NULL" : "'" + repository + "'");
    return id;
  }

  private String newPayload(String identity, String version, String status) {
    String id = UUID.randomUUID().toString();
    execute(
        "INSERT INTO payloads (payload_id, payload_type, payload_name, tenant_id,"
            + " payload_identity, payload_version, payload_status, payload_execution_arch,"
            + " payload_arguments, payload_prerequisites) VALUES ('%s', 'Command', 'p', '%s',"
            + " '%s', '%s', '%s', 'ALL_ARCHITECTURES', '[]', '[]')",
        id, DEFAULT_TENANT_UUID, identity, version, status);
    return id;
  }

  private String latestApproved(String identity) {
    List<String> rows =
        entityManager
            .createNativeQuery(
                "SELECT payload_identity_latest_approved_payload_id FROM payload_identities"
                    + " WHERE payload_identity_id = '%s'".formatted(identity))
            .getResultList();
    return rows.get(0);
  }

  private void runMigration() {
    withConnection(entityManager, connection -> migration.migrate(contextOn(connection)));
  }

  private void execute(String sql, Object... args) {
    withConnection(
        entityManager,
        connection -> {
          try (var statement = connection.createStatement()) {
            statement.execute(sql.formatted(args));
          }
        });
  }

  @Nested
  @DisplayName("Backfill of the newest approved version")
  class Backfill {

    @Test
    @DisplayName("Given several approved versions should point at the highest by semver")
    void given_severalApprovedVersions_should_pickTheHighestBySemver() {
      // Arrange
      String identity = newIdentity(null);
      newPayload(identity, "1.9.0", "APPROVED");
      String highest = newPayload(identity, "1.10.0", "VERIFIED");
      newPayload(identity, "2.0.0", "DRAFT");
      entityManager.flush();

      // Act
      runMigration();

      // Assert
      assertThat(latestApproved(identity)).isEqualTo(highest);
    }

    @Test
    @DisplayName(
        "Given a local payload with one version should point at it, leaving latest_version null")
    void given_localSingleVersion_should_pointAtItWithoutLatestVersion() {
      // Arrange
      String identity = newIdentity(null);
      String only = newPayload(identity, "1.0.0", "UNVERIFIED");
      entityManager.flush();

      // Act
      runMigration();

      // Assert
      assertThat(latestApproved(identity)).isEqualTo(only);
      assertThat(
              entityManager
                  .createNativeQuery(
                      "SELECT payload_identity_latest_version FROM payload_identities"
                          + " WHERE payload_identity_id = '%s'".formatted(identity))
                  .getSingleResult())
          .isNull();
    }

    @Test
    @DisplayName("Given an uninstalled managed identity should keep latest_version null")
    void given_uninstalledManagedIdentity_should_keepLatestVersionNull() {
      // Arrange
      String identity = newIdentity("https://catalog.example.invalid");
      String approved = newPayload(identity, "1.0.0", "VERIFIED");
      entityManager.flush();

      // Act
      runMigration();

      // Assert
      assertThat(latestApproved(identity)).isEqualTo(approved);
      assertThat(
              entityManager
                  .createNativeQuery(
                      "SELECT payload_identity_latest_version FROM payload_identities"
                          + " WHERE payload_identity_id = '%s'".formatted(identity))
                  .getSingleResult())
          .isNull();
    }

    @Test
    @DisplayName("Given only drafts should leave the newest approved version null")
    void given_onlyDrafts_should_leaveNull() {
      // Arrange
      String identity = newIdentity(null);
      newPayload(identity, "1.0.0", "DRAFT");
      entityManager.flush();

      // Act
      runMigration();

      // Assert
      assertThat(latestApproved(identity)).isNull();
    }

    @Test
    @DisplayName("Given a rerun should keep the value already backfilled")
    void given_rerun_should_keepTheBackfilledValue() {
      // Arrange
      String identity = newIdentity(null);
      String first = newPayload(identity, "1.0.0", "APPROVED");
      entityManager.flush();
      runMigration();

      // Act
      newPayload(identity, "2.0.0", "APPROVED");
      runMigration();

      // Assert
      assertThat(latestApproved(identity)).isEqualTo(first);
    }
  }

  @Nested
  @DisplayName("Unique index on a version")
  class VersionIndex {

    @Test
    @DisplayName("Given two drafts of one payload should allow the same version string")
    void given_twoDraftsWithSameVersion_should_insertBoth() {
      // Arrange
      String identity = newIdentity(null);

      // Act
      newPayload(identity, "1.0.0", "DRAFT");
      newPayload(identity, "1.0.0", "DRAFT");
      entityManager.flush();

      // Assert
      assertThat(
              entityManager
                  .createNativeQuery(
                      "SELECT count(*) FROM payloads WHERE payload_identity = '%s'"
                          .formatted(identity))
                  .getSingleResult())
          .isEqualTo(2L);
    }

    @Test
    @DisplayName("Given two non-drafts with no status should reject the same version string")
    void given_twoNonDraftsWithNoStatus_should_rejectSameVersion() {
      // Arrange
      String identity = newIdentity(null);
      String insert =
          "INSERT INTO payloads (payload_id, payload_type, payload_name, tenant_id,"
              + " payload_identity, payload_version, payload_status, payload_execution_arch,"
              + " payload_arguments, payload_prerequisites) VALUES ('%s', 'Command', 'p', '%s',"
              + " '%s', '1.0.0', NULL, 'ALL_ARCHITECTURES', '[]', '[]')";
      execute(insert, UUID.randomUUID(), DEFAULT_TENANT_UUID, identity);

      // Act / Assert
      assertThatThrownBy(() -> execute(insert, UUID.randomUUID(), DEFAULT_TENANT_UUID, identity))
          .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("The unique index on a version excludes drafts")
    void given_uniqueIndex_should_excludeDrafts() {
      // Assert
      String definition =
          (String)
              entityManager
                  .createNativeQuery(
                      "SELECT indexdef FROM pg_indexes"
                          + " WHERE indexname = 'payloads_identity_version_unique'")
                  .getSingleResult();
      assertThat(definition).contains("UNIQUE").contains("DRAFT");
    }
  }

  @Nested
  @DisplayName("Collector payloads deprecated before the migration")
  class CollectorPayloads {

    private String newCollectorIdentity() {
      String typeId = UUID.randomUUID().toString();
      execute(
          "INSERT INTO collector_types (collector_type_id, collector_type_name, tenant_id)"
              + " VALUES ('%s', '%s', '%s')",
          typeId, "type-" + typeId, DEFAULT_TENANT_UUID);
      String identity = UUID.randomUUID().toString();
      execute(
          "INSERT INTO payload_identities (payload_identity_id, tenant_id, payload_source,"
              + " payload_collector_type) VALUES ('%s', '%s', 'COMMUNITY', '%s')",
          identity, DEFAULT_TENANT_UUID, typeId);
      return identity;
    }

    private String statusOf(String payload) {
      return (String)
          entityManager
              .createNativeQuery(
                  "SELECT payload_status FROM payloads WHERE payload_id = '%s'".formatted(payload))
              .getSingleResult();
    }

    @Test
    @DisplayName("Given a deprecated collector payload should keep its status and stay latest")
    void given_deprecatedCollectorPayload_should_keepStatusAndStayLatest() {
      // Arrange
      String identity = newCollectorIdentity();
      String deprecated = newPayload(identity, "1.0.0", "DEPRECATED");
      entityManager.flush();

      // Act
      runMigration();

      // Assert
      assertThat(statusOf(deprecated)).isEqualTo("DEPRECATED");
      assertThat(latestApproved(identity)).isEqualTo(deprecated);
    }

    @Test
    @DisplayName("Given a deprecated collector payload should be deletable after the migration")
    void given_deprecatedCollectorPayload_should_beDeletableAfterMigration() {
      // Arrange
      String identity = newCollectorIdentity();
      String deprecated = newPayload(identity, "1.0.0", "DEPRECATED");
      entityManager.flush();
      runMigration();

      // Act
      execute("DELETE FROM payloads WHERE payload_id = '%s'", deprecated);

      // Assert
      assertThat(
              entityManager
                  .createNativeQuery(
                      "SELECT count(*) FROM payloads WHERE payload_id = '%s'".formatted(deprecated))
                  .getSingleResult())
          .isEqualTo(0L);
    }
  }
}
