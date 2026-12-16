package io.openaev.database.repository;

import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.model.StixBundleQueueItemProcessingStatus;
import java.time.Instant;
import java.util.Collection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface StixBundleQueueItemRepository extends JpaRepository<StixBundleQueueItem, String> {
  /**
   * Fetch single queued item from a specific tenant; always fetch a free item, skip locked items
   *
   * @param tenantId the tenant to operate in
   * @return a single queued item for processing
   */
  @Query(
      value =
          """
      SELECT sbqi.stix_bundle_queue_item_id
          , sbqi.stix_bundle_queue_item_contents
          , sbqi.stix_bundle_queue_item_processing_status
          , sbqi.stix_bundle_queue_item_last_processed_at
          , sbqi.stix_bundle_queue_item_created_at
          , sbqi.stix_bundle_queue_item_updated_at
          , sbqi.stix_bundle_queue_item_user
          , sbqi.tenant_id
      FROM stix_bundle_queue_items sbqi
      WHERE sbqi.tenant_id = :tenantId
        AND sbqi.stix_bundle_queue_item_processing_status = 'PENDING'
      ORDER BY sbqi.stix_bundle_queue_item_last_processed_at ASC
          , sbqi.stix_bundle_queue_item_created_at ASC
      LIMIT 1
      FOR UPDATE SKIP LOCKED
    """,
      nativeQuery = true)
  StixBundleQueueItem fetchNextItemFromTenant(@Param("tenantId") String tenantId);

  long deleteByTenantIdAndProcessingStatusInAndLastProcessedAtBefore(
      String tenantId,
      Collection<StixBundleQueueItemProcessingStatus> processingStatuses,
      Instant processedBefore);
}
