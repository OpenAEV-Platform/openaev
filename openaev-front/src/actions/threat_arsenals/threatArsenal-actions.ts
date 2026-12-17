import type { Dispatch } from 'redux';

import { getReferential, simpleCall, simpleDelCall, simplePostCall, simplePutCall } from '../../utils/Action';
import type {
  InjectorContractSearchPaginationInput, PayloadCustomizationUpdateInput, PayloadUsageMoveInput, SearchPaginationInput,
  ThreatArsenalActionCreateInput, ThreatArsenalActionIdsInput, ThreatArsenalActionUpdateInput,
  ThreatArsenalApproveInput, ThreatArsenalRejectInput, ThreatArsenalReopenInput,
} from '../../utils/api-types';
import { arrayOfSecurityPlatforms } from '../assets/asset-schema';

const THREAT_ARSENAL_URI = '/api/threat_arsenals';

export const searchThreatArsenalActions = (paginationInput: InjectorContractSearchPaginationInput) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/search`, paginationInput);
};

export const searchNonTabletopThreatArsenalActions = (paginationInput: InjectorContractSearchPaginationInput) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/search/non-tabletop`, paginationInput);
};

export const addThreatArsenalAction = (data: ThreatArsenalActionCreateInput) => {
  return simplePostCall(THREAT_ARSENAL_URI, data, {}, true, true);
};

export const fetchThreatArsenalVersionChanges = (actionId: string) => simpleCall(`${THREAT_ARSENAL_URI}/${actionId}/changes`);

export const fetchThreatArsenalAction = (actionId: string) => {
  const uri = `${THREAT_ARSENAL_URI}/${actionId}`;
  return simpleCall(uri);
};

export const updateThreatArsenalAction = (actionId: string, data: ThreatArsenalActionUpdateInput) => {
  const uri = `${THREAT_ARSENAL_URI}/${actionId}`;
  return simplePutCall(uri, data, {}, true, true);
};

export const fetchThreatArsenalActionOfPayload = (payloadId: string) => simpleCall(`${THREAT_ARSENAL_URI}/payloads/${payloadId}/action`);

export const fetchThreatArsenalVersions = (actionId: string, notifyError = true) => simpleCall(`${THREAT_ARSENAL_URI}/${actionId}/versions`, undefined, notifyError);

export const fetchThreatArsenalUsages = (actionId: string) => simpleCall(`${THREAT_ARSENAL_URI}/${actionId}/usages`);

export const fetchThreatArsenalUsageCounts = (actionId: string) => simpleCall(`${THREAT_ARSENAL_URI}/${actionId}/usage-counts`);

export const moveThreatArsenalUsages = (actionId: string, input: PayloadUsageMoveInput) => simplePostCall(`${THREAT_ARSENAL_URI}/${actionId}/usages/move`, input);
export const searchThreatArsenalHistory = (actionId: string, input: SearchPaginationInput) => simplePostCall(`${THREAT_ARSENAL_URI}/${actionId}/history/search`, input);

export const customizeThreatArsenalAction = (actionId: string) => simplePostCall(`${THREAT_ARSENAL_URI}/${actionId}/customize`);

export const fetchThreatArsenalCustomization = (actionId: string) => simpleCall(`${THREAT_ARSENAL_URI}/${actionId}/customization`);

export const updateThreatArsenalCustomization = (actionId: string, input: PayloadCustomizationUpdateInput) => simplePostCall(`${THREAT_ARSENAL_URI}/${actionId}/customization/update`, input);

export const fetchThreatArsenalOlderVersionsInUse = (input: ThreatArsenalActionIdsInput) => simplePostCall(`${THREAT_ARSENAL_URI}/older-versions-in-use`, input);

export const keepThreatArsenalOlderVersions = (actionId: string) => simplePutCall(`${THREAT_ARSENAL_URI}/${actionId}/older-versions-kept`, undefined, undefined, true, false);

export const showThreatArsenalOlderVersions = (actionId: string) => simpleDelCall(`${THREAT_ARSENAL_URI}/${actionId}/older-versions-kept`, undefined, true, false);

// Payload approval: approve / reject need "Approve content" and act on the pending version when
// there is one; errors (nothing pending, content changed since shown, missing reason) are surfaced
// by the default error handling.
// notifyError false: the caller handles errors itself (e.g. a 403 when Approve content was removed).
export const approveThreatArsenalAction = (actionId: string, data: ThreatArsenalApproveInput, notifyError = true) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/${actionId}/approve`, data, undefined, notifyError);
};

export const rejectThreatArsenalAction = (actionId: string, data: ThreatArsenalRejectInput, notifyError = true) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/${actionId}/reject`, data, undefined, notifyError);
};

// Moves an approved or rejected version back to pending approval, to review it again.
export const reopenThreatArsenalAction = (actionId: string, data: ThreatArsenalReopenInput, notifyError = true) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/${actionId}/reopen`, data, undefined, notifyError);
};

// Approval history of the action's payload (who created, edited, approved or rejected it), newest first.
export const fetchThreatArsenalActionApprovals = (actionId: string) => {
  return simpleCall(`${THREAT_ARSENAL_URI}/${actionId}/approvals`);
};

export const duplicateThreatArsenalAction = (actionId: string) => {
  const uri = `${THREAT_ARSENAL_URI}/${actionId}/duplicate`;
  return simplePostCall(uri, {});
};

export const exportThreatArsenalAction = (actionId: string) => {
  return simpleCall(`${THREAT_ARSENAL_URI}/${actionId}/export`, {
    params: { include: true },
    headers: { Accept: 'application/zip' },
    responseType: 'blob',
  });
};

export const importThreatArsenalAction = (content: FormData) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/import`, content, { params: { include: true } }, true, true);
};

export const deleteThreatArsenalAction = (actionId: string) => {
  return simpleDelCall(`${THREAT_ARSENAL_URI}/${actionId}`, {}, true, true);
};

export const bulkDeleteThreatArsenalActions = (input: InjectorContractSearchPaginationInput) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/bulk-delete`, input, {}, true, true);
};

// Distinct authors + counts for the current filters, so the sidebar can keep
// every author visible and grey out the zero-count ones (like the domain facet).
export const fetchThreatArsenalAuthorCounts = (input: SearchPaginationInput) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/author-counts`, input);
};

// Platform + payload-status counts for the current filters, so the fixed-universe
// sidebar facets show live counts like the domain and author facets.
export const fetchThreatArsenalFacetCounts = (input: SearchPaginationInput) => {
  return simplePostCall(`${THREAT_ARSENAL_URI}/facet-counts`, input);
};

// Security platforms carrying detection remediations for this action (scoped
// endpoint for users without the global security-platform read capability).
export const fetchSecurityPlatformsForActionRemediation = (actionId: string) => (dispatch: Dispatch) => {
  const uri = `${THREAT_ARSENAL_URI}/${actionId}/security-platforms`;
  return getReferential(arrayOfSecurityPlatforms, uri)(dispatch);
};

export const exportThreatArsenalCsvMapper = (searchPaginationInput: SearchPaginationInput | undefined) => {
  const uri = `${THREAT_ARSENAL_URI}/export/csv`;
  return simplePostCall(uri, searchPaginationInput).then((response) => {
    return {
      data: response.data,
      filename: response.headers['content-disposition'].split('filename=')[1],
    };
  });
};
