package io.openaev.database.repository;

import io.openaev.database.model.CollectorMitigation;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.Repository;

/**
 * Read access typed on the collector kind, so a search can filter and sort on its own fields (the
 * external id), which {@link MitigationRepository} does not know.
 */
public interface CollectorMitigationRepository
    extends Repository<CollectorMitigation, String>,
        JpaSpecificationExecutor<CollectorMitigation> {}
