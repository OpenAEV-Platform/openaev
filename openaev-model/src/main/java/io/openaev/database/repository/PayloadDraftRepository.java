package io.openaev.database.repository;

import io.openaev.database.model.payload.draft.PayloadDraft;
import java.util.Optional;
import org.springframework.data.repository.Repository;

public interface PayloadDraftRepository extends Repository<PayloadDraft, String> {

  Optional<PayloadDraft> findById(String id);
}
