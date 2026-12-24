package io.openaev.migration;

import static io.openaev.service.account.AdminPrivilegeService.PLATFORM_ADMIN_ACCESS;

import java.sql.PreparedStatement;
import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

/**
 * Adds the protection flag of a group: a protected group (the administrators group of the platform
 * and of each tenant) is shown as a Danger Zone and cannot be deleted.
 *
 * <p>Only the platform administrators group is flagged here, by its fixed id. Each tenant's Admin
 * group has no fixed id (the tenant datapack created it with a random one), so it is flagged, or
 * restored when it was deleted, by the {@code V20261214_Protected_admin_group} datapack.
 */
@Component
public class V6_20261221100000000__Add_group_protected extends BaseJavaMigration {

  @Override
  public void migrate(Context context) throws Exception {
    try (Statement statement = context.getConnection().createStatement()) {
      statement.execute(
          "ALTER TABLE groups ADD COLUMN IF NOT EXISTS group_protected BOOLEAN NOT NULL DEFAULT false");
    }
    // One row at most
    try (PreparedStatement statement =
        context
            .getConnection()
            .prepareStatement(
                "UPDATE groups SET group_protected = true WHERE group_id = ? AND tenant_id IS NULL")) {
      statement.setString(1, PLATFORM_ADMIN_ACCESS.groupId());
      statement.executeUpdate();
    }
  }
}
