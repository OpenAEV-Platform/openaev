package io.openaev.service.stix;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.openaev.context.TxCtx;
import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.model.StixBundleQueueItemProcessingStatus;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import io.openaev.opencti.connectors.ConnectorBase;
import io.openaev.opencti.connectors.service.OpenCTIConnectorService;
import io.openaev.opencti.dto.CTIEvent;
import io.openaev.opencti.service.OpenCTIEnrichmentService;
import io.openaev.service.UserService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.opensearch.client.util.TriFunction;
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
    private final TriFunction<C, String, StixBundleQueueItem, StixBundleQueueItem> handler;

    public HandlerForClass(
        Class<C> cls, TriFunction<C, String, StixBundleQueueItem, StixBundleQueueItem> handler) {
      this.cls = cls;
      this.handler = handler;
    }

    public StixBundleQueueItem handle(String tenantId, StixBundleQueueItem inputItem)
        throws JsonProcessingException {
      return handler.apply(mapper.readValue(inputItem.getContents(), cls), tenantId, inputItem);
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
  public StixBundleQueueItem processQueuedBundle(String tenantId) {
    StixBundleQueueItem item = fetchNextItemFromTenant(tenantId);
    if (item != null) {
      for (HandlerForClass<?> handler : handlers) {
        try {
          item = handler.handle(tenantId, item);
          break;
        } catch (Exception e) {
          log.info("Could not process bundle");
        }
      }
      item.setLastProcessedAt(Instant.now());
    }
    return item;
  }

  private StixBundleQueueItem processCTIEvent(
      CTIEvent ctiEvent, String tenantId, StixBundleQueueItem item) {
    try {
      // assume the opencti connector user if dealing with a CTIEvent
      Optional<User> caller = openCTIConnectorService.getConnectorAssociatedUser(tenantId);
      if(caller.isEmpty()) {
        return  item;
      }
      openCTIEnrichmentService.processBundle(TxCtx.forTenant(tenantId), ctiEvent, tenantId, caller.get());
      item.setProcessingStatus(StixBundleQueueItemProcessingStatus.PROCESSED);
    } catch (Exception e) {
      item.setProcessingStatus(StixBundleQueueItemProcessingStatus.ERROR);
    }
    return item;
  }

  private StixBundleQueueItem fromRawStixBundle(String rawStixBundle, String tenantId) {
    StixBundleQueueItem item = new StixBundleQueueItem();
    item.setContents(rawStixBundle);
    item.setProcessingStatus(StixBundleQueueItemProcessingStatus.PENDING);
    item.setTenant(new Tenant(tenantId));
    return item;
  }
}
