package io.openaev.utils.fixtures;

import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.model.StixBundleQueueItemProcessingStatus;
import io.openaev.database.model.Tenant;

public class StixBundleQueueItemFixture {
  public static StixBundleQueueItem getDefaultStixBundleQueueItem() {
    StixBundleQueueItem item = new StixBundleQueueItem();
    item.setContents("{}");
    item.setProcessingStatus(StixBundleQueueItemProcessingStatus.PENDING);
    item.setTenant(new Tenant(Tenant.DEFAULT_TENANT_UUID));
    return item;
  }

  public static StixBundleQueueItem getDefaultStixBundleQueueItemWithContents(String contents) {
    StixBundleQueueItem item = getDefaultStixBundleQueueItem();
    item.setContents(contents);
    return item;
  }

  public static StixBundleQueueItem getDefaultStixBundleQueueItemWithContentsAndTenant(
      String contents, String tenantId) {
    StixBundleQueueItem item = getDefaultStixBundleQueueItemWithContents(contents);
    item.setTenant(new Tenant(tenantId));
    return item;
  }
}
