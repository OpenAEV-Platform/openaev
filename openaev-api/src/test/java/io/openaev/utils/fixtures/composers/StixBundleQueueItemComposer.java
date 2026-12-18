package io.openaev.utils.fixtures.composers;

import io.openaev.database.model.StixBundleQueueItem;
import io.openaev.database.repository.StixBundleQueueItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StixBundleQueueItemComposer extends ComposerBase<StixBundleQueueItem> {
  private final StixBundleQueueItemRepository stixBundleQueueItemRepository;

  public class Composer extends InnerComposerBase<StixBundleQueueItem> {
    private final StixBundleQueueItem stixBundleQueueItem;

    public Composer(StixBundleQueueItem stixBundleQueueItem) {
      this.stixBundleQueueItem = stixBundleQueueItem;
    }

    @Override
    public Composer persist() {
      stixBundleQueueItemRepository.save(this.stixBundleQueueItem);
      return this;
    }

    @Override
    public Composer delete() {
      stixBundleQueueItemRepository.delete(this.stixBundleQueueItem);
      return this;
    }

    @Override
    public StixBundleQueueItem get() {
      return this.stixBundleQueueItem;
    }
  }

  public Composer forStixBundleQueueItem(StixBundleQueueItem item) {
    this.generatedItems.add(item);
    return new Composer(item);
  }
}
