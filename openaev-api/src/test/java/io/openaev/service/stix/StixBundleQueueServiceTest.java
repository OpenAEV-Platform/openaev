package io.openaev.service.stix;

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;

import io.openaev.IntegrationTest;
import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@Transactional
public class StixBundleQueueServiceTest extends IntegrationTest {
  @Autowired private StixBundleQueueService stixBundleQueueService;
  @Autowired private StixBundleQueueItemRepository stixBundleQueueItemRepository;

  @Test
  @DisplayName("Item is enqueued")
  void itemIsEnqueued() {
    String rawStixBundle = "fake stix bundle";

    // act
    StixBundleQueueItem item =
        stixBundleQueueService.enqueueRawStixBundle(rawStixBundle, Tenant.DEFAULT_TENANT_UUID);

    // assert
    assertThat(stixBundleQueueItemRepository.findById(item.getId()))
        .isPresent()
        .get()
        .isEqualTo(item);
  }
}
