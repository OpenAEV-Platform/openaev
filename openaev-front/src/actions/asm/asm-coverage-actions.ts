import { type Dispatch } from 'redux';

import { postReferential } from '../../utils/Action';
import { asmCoverageRequest } from './asm-coverage-schema';

// On error postReferential resolves with the error bag instead of throwing: result is then absent.
export interface AsmCoverageResult { result?: { asm_coverage_request_output_scenario?: string } }

// Backend: io.openaev.api.asm.AsmCoverageApi — creates a scenario covering the asset's ASM findings.
// buildUri adds the /tenants/{tenantId} prefix.
export const coverAsmFindingsOnAsset = (assetId: string) => (dispatch: Dispatch): Promise<AsmCoverageResult> => {
  return postReferential(asmCoverageRequest, `/api/assets/${assetId}/asm-findings/cover`, undefined)(dispatch);
};
