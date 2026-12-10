package io.openaev.utils.fixtures;

import io.openaev.database.model.Asset;
import io.openaev.database.model.FindingLocation;
import io.openaev.database.model.FindingLocationKeys;
import io.openaev.database.model.User;

public class FindingLocationFixture {
  public static FindingLocation createDefaultLocation() {
    return new FindingLocation();
  }

  /** The location of an asset, keyed: the asset must already have its id. */
  public static FindingLocation createAssetLocation(Asset asset) {
    FindingLocation location = new FindingLocation();
    location.setAsset(asset);
    location.setLocationKey(FindingLocationKeys.keyOf(asset.getId(), null));
    return location;
  }

  /** The location of a user, keyed: the user must already have its id. */
  public static FindingLocation createUserLocation(User user) {
    FindingLocation location = new FindingLocation();
    location.setUser(user);
    location.setLocationKey(FindingLocationKeys.keyOf(null, user.getId()));
    return location;
  }
}
