package io.openaev.service.stix;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.model.StixBundleQueueItemProcessingStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.opencti.service.OpenCTIEnrichmentService;
import io.openaev.utils.TriVoid;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class StixBundleQueueService {
  private static final Set<StixBundleQueueItemProcessingStatus> DELETABLE_STATUSES =
      EnumSet.of(
          StixBundleQueueItemProcessingStatus.PROCESSED, StixBundleQueueItemProcessingStatus.ERROR);

  private final StixBundleQueueItemRepository stixBundleQueueItemRepository;
  private final OpenCTIEnrichmentService openCTIEnrichmentService;
  private final ObjectMapper mapper;
  private final TenantScopedTransaction tenantTx;

  @Getter
  private class HandlerForClass<C> {
    private final Class<C> cls;
    private final TriVoid<C, String, User> handler;

    public HandlerForClass(Class<C> cls, TriVoid<C, String, User> handler) {
      this.cls = cls;
      this.handler = handler;
    }

    /**
     * Runs the handler in its own transaction: a failure that marks it rollback-only rolls back the
     * processing alone, and the caller's transaction can still save the item's status.
     */
    public void handle(String tenantId, StixBundleQueueItem inputItem)
        throws JsonProcessingException {
      C input = mapper.readValue(inputItem.getContents(), cls);
      tenantTx.executeNew(
          TxCtx.forTenant(tenantId), () -> handler.apply(input, tenantId, inputItem.getUser()));
    }
  }

  private final List<HandlerForClass<?>> handlers =
      List.of(new HandlerForClass<>(CTIEvent.class, this::processCTIEvent));

  public StixBundleQueueItem enqueueRawStixBundle(
      String rawStixBundle, String tenantId, User caller) {
    return stixBundleQueueItemRepository.save(fromRawStixBundle(rawStixBundle, tenantId, caller));
  }

  private StixBundleQueueItem fetchNextItemFromTenant(String tenantId) {
    return stixBundleQueueItemRepository.fetchNextItemFromTenant(tenantId);
  }

  @Transactional
  public void popAndProcessQueuedBundleInTenant(String tenantId) {
    StixBundleQueueItem item = fetchNextItemFromTenant(tenantId);
    if (item != null) {
      // try every handler until one processes the input successfully
      // FIXME: review this pattern when adding more handlers to avoid selecting one that only
      // accidentally succeeds.
      for (HandlerForClass<?> handler : handlers) {
        try {
          handler.handle(tenantId, item);
          item.setProcessingStatus(StixBundleQueueItemProcessingStatus.PROCESSED);
          break;
        } catch (Exception e) {
          log.info(
              "Could not process bundle from queue item ID '{}' with handler for object class {}; tenant {}",
              item.getId(),
              handler.getCls(),
              tenantId,
              e);
          item.setProcessingStatus(StixBundleQueueItemProcessingStatus.ERROR);
        }
      }
      item.setLastProcessedAt(Instant.now());
      stixBundleQueueItemRepository.save(item);
    }
  }

  /**
   * Deletes the items processed or in error whose last processing is before {@code
   * processedBefore}: an item still pending or to retry is kept. Loads each item before deleting
   * it, so that its entity listeners run.
   *
   * @return the number of items deleted
   */
  @Transactional
  public long deleteItemsProcessedBefore(String tenantId, Instant processedBefore) {
    return stixBundleQueueItemRepository
        .deleteByTenantIdAndProcessingStatusInAndLastProcessedAtBefore(
            tenantId, DELETABLE_STATUSES, processedBefore);
  }

  /**
   * Handler for CTIEvent objects (deserialised from an OpenCTI input CTI event)
   *
   * @param ctiEvent the event to process
   * @param tenantId the tenant in which the event should be processed
   * @param caller the user to associate to the ingestion
   */
  private void processCTIEvent(CTIEvent ctiEvent, String tenantId, User caller) {
    if (openCTIEnrichmentService.processBundle(
            TxCtx.forTenant(tenantId), ctiEvent, tenantId, caller)
        == null) {
      throw new IllegalStateException("OpenCTI bundle processing failed");
    }
  }

  private StixBundleQueueItem fromRawStixBundle(
      String rawStixBundle, String tenantId, User caller) {
    StixBundleQueueItem item = new StixBundleQueueItem();
    item.setContents(rawStixBundle);
    item.setProcessingStatus(StixBundleQueueItemProcessingStatus.PENDING);
    item.setUser(caller);
    item.setTenant(new Tenant(tenantId));
    return item;
  }
}
