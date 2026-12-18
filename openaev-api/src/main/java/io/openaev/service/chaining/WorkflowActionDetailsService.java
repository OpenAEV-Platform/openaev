package io.openaev.service.chaining;

import io.openaev.context.TxCtx;
import io.openaev.database.model.InjectorContract;
import io.openaev.database.model.Payload;
import io.openaev.database.raw.RawDocument;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.injector_contract.InjectorContractService;
import io.openaev.rest.payload.service.PayloadService;
import io.openaev.rest.payload.service.PayloadService.PayloadWithRelatedEntities;
import jakarta.annotation.Nullable;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the action of a workflow step runs, read through the workflow: chaining steps persist no
 * inject before execution, so a user granted on the simulation or scenario reads it without access
 * to the threat arsenal. Each read throws {@code ElementNotFoundException} when no step of the
 * workflow uses the contract.
 */
@Service
@RequiredArgsConstructor
public class WorkflowActionDetailsService {

  private final InjectorContractService injectorContractService;
  private final PayloadService payloadService;
  private final DocumentService documentService;

  /** A step's contract with its payload, {@code null} when the contract has none. */
  public record WorkflowActionDetails(
      InjectorContract injectorContract, @Nullable PayloadWithRelatedEntities payload) {}

  @Transactional(readOnly = true)
  public WorkflowActionDetails findActionDetails(
      TxCtx ctx, String workflowId, String injectorContractId) {
    InjectorContract injectorContract =
        injectorContractService.injectorContractForWorkflow(ctx, injectorContractId, workflowId);
    return new WorkflowActionDetails(
        injectorContract,
        payloadService.findPayloadWithRelatedEntities(injectorContract).orElse(null));
  }

  /** Empty when the contract has no payload. */
  @Transactional(readOnly = true)
  public List<RawDocument> findPayloadDocuments(
      TxCtx ctx, String workflowId, String injectorContractId) {
    Payload payload =
        injectorContractService
            .injectorContractForWorkflow(ctx, injectorContractId, workflowId)
            .getPayload();
    return payload == null ? List.of() : documentService.documentsForPayload(ctx, payload.getId());
  }
}
