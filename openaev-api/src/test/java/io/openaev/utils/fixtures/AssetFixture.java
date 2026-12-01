package io.openaev.utils.fixtures;

import io.openaev.database.model.Asset;
import io.openaev.database.model.Tenant;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;

public class AssetFixture {

  public static Asset createDefaultAsset(@NotNull final String name) {
    Asset asset = new Asset();
    asset.setCreatedAt(Instant.now());
    asset.setUpdatedAt(Instant.now());
    asset.setName(name);
    asset.setDescription("asset description");
    // assets is tenant-active: the row is stamped with the default tenant, and a test that needs
    // another tenant sets it on the result.
    asset.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    return asset;
  }
}
