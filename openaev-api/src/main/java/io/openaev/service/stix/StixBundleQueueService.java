package io.openaev.service.stix;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.model.StixBundleQueueItemProcessingStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.opencti.service.OpenCTIEnrichmentService;
import io.openaev.utils.TriVoid;
import java.time.Instant;
import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class StixBundleQueueService {
  private final StixBundleQueueItemRepository stixBundleQueueItemRepository;
  private final OpenCTIEnrichmentService openCTIEnrichmentService;
  private final OpenCTIConnectorService openCTIConnectorService;
  private final ObjectMapper mapper;

  @Getter
  private class HandlerForClass<C> {
    private final Class<C> cls;
    private final TriVoid<C, String, User> handler;

    public HandlerForClass(Class<C> cls, TriVoid<C, String, User> handler) {
      this.cls = cls;
      this.handler = handler;
    }

    public void handle(String tenantId, StixBundleQueueItem inputItem, User caller)
        throws JsonProcessingException {
      handler.apply(mapper.readValue(inputItem.getContents(), cls), tenantId, caller);
    }
  }

  private final List<HandlerForClass<?>> handlers =
      List.of(new HandlerForClass<>(CTIEvent.class, this::processCTIEvent));

  public StixBundleQueueItem enqueueRawStixBundle(String rawStixBundle, String tenantId) {
    return stixBundleQueueItemRepository.save(fromRawStixBundle(rawStixBundle, tenantId));
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public StixBundleQueueItem fetchNextItemFromTenant(String tenantId) {
    return stixBundleQueueItemRepository.fetchNextItemFromTenant(tenantId);
  }

  @Transactional
  public StixBundleQueueItem popAndProcessQueuedBundleAs(String tenantId, User caller) {
    StixBundleQueueItem item = fetchNextItemFromTenant(tenantId);
    if (item != null) {
      // try every handler until one processes the input successfully
      // FIXME: review this pattern when adding more handlers to avoid selecting one that only
      // accidentally succeeds.
      for (HandlerForClass<?> handler : handlers) {
        try {
          handler.handle(tenantId, item, caller);
          item.setProcessingStatus(StixBundleQueueItemProcessingStatus.PROCESSED);
          break;
        } catch (Exception e) {
          log.info("Could not process bundle with handler", e);
          item.setProcessingStatus(StixBundleQueueItemProcessingStatus.ERROR);
        }
      }
      item.setLastProcessedAt(Instant.now());
      item = stixBundleQueueItemRepository.save(item);
    }
    return item;
  }

  /**
   * Handler for CTIEvent objects (deserialised from an OpenCTI input CTI event)
   *
   * @param ctiEvent the event to process
   * @param tenantId the tenant in which the event should be processed
   * @param caller the user to associate to the ingestion
   */
  private void processCTIEvent(CTIEvent ctiEvent, String tenantId, User caller) {
    openCTIEnrichmentService.processBundle(TxCtx.forTenant(tenantId), ctiEvent, tenantId, caller);
  }

  private StixBundleQueueItem fromRawStixBundle(String rawStixBundle, String tenantId) {
    StixBundleQueueItem item = new StixBundleQueueItem();
    item.setContents(rawStixBundle);
    item.setProcessingStatus(StixBundleQueueItemProcessingStatus.PENDING);
    item.setTenant(new Tenant(tenantId));
    return item;
  }
}
