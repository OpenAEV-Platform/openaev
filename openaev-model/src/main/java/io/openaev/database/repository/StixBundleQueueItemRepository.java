package io.openaev.database.repository;

import io.openaev.database.model.StixBundleQueueItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface StixBundleQueueItemRepository extends JpaRepository<StixBundleQueueItem, String> {}
