import { simplePostCall } from '../../utils/Action';
import { type Page } from '../../components/common/queryable/Page';
import { type SearchPaginationInput } from '../../utils/api-types';

// Backend DTO: io.openaev.api.asm.dto.AsmFindingOutput — not yet in api-types.d.ts, regenerate with
// `yarn generate-types-from-api` once the backend is restarted with this endpoint.
export type AsmSeverity = 'INFO' | 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL';
export type AsmFindingType = 'CVE' | 'SSL_CERTIFICATE' | 'EXPOSED_SERVICE' | 'MISCONFIGURATION' | 'INFORMATION_DISCLOSURE';
export type AsmFindingStatus = 'VALIDATED' | 'NOT_VALIDATED';

export interface AsmFindingOutput {
  asm_finding_id: string;
  asm_finding_title: string;
  asm_finding_severity: AsmSeverity;
  asm_finding_type?: AsmFindingType;
  asm_finding_external_id?: string;
  asm_finding_external_uri?: string;
  asm_finding_last_seen?: string;
  asm_finding_asset_id: string;
  asm_finding_status: AsmFindingStatus;
  asm_finding_finding_id?: string;
}

export const searchAsmFindingsOnAsset = (
  assetId: string,
  searchPaginationInput: SearchPaginationInput,
): Promise<{ data: Page<AsmFindingOutput> }> => {
  return simplePostCall(`/api/assets/${assetId}/asm-findings/search`, searchPaginationInput);
};
