package io.openaev.migration;

import static io.openaev.database.model.Tenant.DEFAULT_TENANT_UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.openaev.IntegrationTest;
import io.openaev.utils.mockUser.WithMockUser;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.api.configuration.Configuration;
import org.flywaydb.core.api.migration.Context;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Verifies, on the live schema, that the migration names drafts saved before drafts had a name: the
 * drafts of a payload get distinct "Draft N from vX" names, a new action's draft takes the action
 * name, and names stay unique per payload.
 *
 * <p>{@code @Transactional} so the DDL that undoes the migration before re-running it rolls back
 * with the test transaction.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
@WithMockUser(isAdmin = true)
@DisplayName("Migration V6_20261210100000000: name payload drafts")
class NamePayloadDraftsMigrationTest extends IntegrationTest {

  @Autowired private V6_20261210100000000__Name_payload_drafts migration;

  private String identityId;

  @BeforeEach
  void beforeEach() {
    // Back to the schema before the migration: drafts without a name.
    execute("DROP INDEX IF EXISTS uq_payload_drafts_name");
    execute("ALTER TABLE payload_drafts ALTER COLUMN payload_draft_name DROP NOT NULL");
    identityId = UUID.randomUUID().toString();
    execute(
        "INSERT INTO payload_identities (identity_id, tenant_id, payload_source) VALUES ('"
            + identityId
            + "', '"
            + DEFAULT_TENANT_UUID
            + "', 'MANUAL')");
  }

  @Test
  @DisplayName("drafts of a payload get distinct names, numbered per version they started from")
  void given_unnamedDrafts_should_getDistinctNames() {
    // Arrange
    String first = insertDraft(identityId, "1.0.0", "{}", "2026-11-20T10:00:00Z");
    String second = insertDraft(identityId, "1.0.0", "{}", "2026-11-21T10:00:00Z");
    String other = insertDraft(identityId, "1.1.0", "{}", "2026-11-22T10:00:00Z");

    // Act
    runMigration();

    // Assert
    assertThat(nameOf(first)).isEqualTo("Draft from v1.0.0");
    assertThat(nameOf(second)).isEqualTo("Draft 2 from v1.0.0");
    assertThat(nameOf(other)).isEqualTo("Draft from v1.1.0");
  }

  @Test
  @DisplayName("a new action's draft takes the action name, or \"Untitled draft\"")
  void given_newActionDrafts_should_takeActionName() {
    // Arrange
    String named = insertDraft(null, null, "{\"action_name\": \"Exfiltrate a file\"}", null);
    String unnamed = insertDraft(null, null, "{}", null);

    // Act
    runMigration();

    // Assert
    assertThat(nameOf(named)).isEqualTo("Exfiltrate a file");
    assertThat(nameOf(unnamed)).isEqualTo("Untitled draft");
  }

  @Test
  @DisplayName("names are unique per payload, case ignored")
  void given_migratedSchema_should_refuseDuplicateName() {
    // Arrange
    runMigration();
    insertNamedDraft(identityId, "Fix the cleanup");

    // Act + Assert
    assertThatThrownBy(() -> insertNamedDraft(identityId, "FIX THE CLEANUP"))
        .hasMessageContaining("uq_payload_drafts_name");
  }

  // -- helpers --

  private void runMigration() {
    withConnection(connection -> migration.migrate(contextOn(connection)));
  }

  private String insertDraft(
      String identity, String sourceVersion, String content, String createdAt) {
    String id = UUID.randomUUID().toString();
    execute(
        "INSERT INTO payload_drafts (payload_draft_id, tenant_id, payload_identity_id,"
            + " payload_draft_source_version, payload_draft_content, payload_draft_created_at)"
            + " VALUES ('"
            + id
            + "', '"
            + DEFAULT_TENANT_UUID
            + "', "
            + quoteOrNull(identity)
            + ", "
            + quoteOrNull(sourceVersion)
            + ", '"
            + content
            + "', "
            + (createdAt == null ? "now()" : "'" + createdAt + "'")
            + ")");
    return id;
  }

  private void insertNamedDraft(String identity, String name) {
    execute(
        "INSERT INTO payload_drafts (payload_draft_id, tenant_id, payload_identity_id,"
            + " payload_draft_content, payload_draft_name) VALUES ('"
            + UUID.randomUUID()
            + "', '"
            + DEFAULT_TENANT_UUID
            + "', '"
            + identity
            + "', '{}', '"
            + name
            + "')");
  }

  private String nameOf(String draftId) {
    List<?> names =
        entityManager
            .createNativeQuery(
                "SELECT payload_draft_name FROM payload_drafts WHERE payload_draft_id = :id")
            .setParameter("id", draftId)
            .getResultList();
    return (String) names.getFirst();
  }

  @FunctionalInterface
  private interface ConnectionWork {
    void run(Connection connection) throws Exception;
  }

  private void withConnection(ConnectionWork work) {
    entityManager
        .unwrap(Session.class)
        .doWork(
            connection -> {
              try {
                work.run(connection);
              } catch (RuntimeException e) {
                throw e;
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            });
  }

  private void execute(String sql) {
    withConnection(
        connection -> {
          try (var statement = connection.createStatement()) {
            statement.execute(sql);
          }
        });
  }

  private static String quoteOrNull(String value) {
    return value == null ? "NULL" : "'" + value + "'";
  }

  private static Context contextOn(Connection connection) {
    return new Context() {
      @Override
      public Configuration getConfiguration() {
        return null;
      }

      @Override
      public Connection getConnection() {
        return connection;
      }
    };
  }
}
