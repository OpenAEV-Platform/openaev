import { simpleCall, simpleDelCall, simplePostCall, simplePutCall } from '../../utils/Action';
import { type MitigationInput } from '../../utils/api-types';

const actionMitigationsUri = (actionId: string) => `/api/threat_arsenals/${actionId}/mitigations`;
const injectMitigationsUri = (injectId: string) => `/api/injects/${injectId}/mitigations`;

export const fetchMitigationVendors = () => simpleCall('/api/mitigations/vendors');

export const fetchActionMitigations = (actionId: string) => simpleCall(actionMitigationsUri(actionId));

export const addActionMitigation = (actionId: string, input: MitigationInput) => simplePostCall(actionMitigationsUri(actionId), input);

export const updateActionMitigation = (actionId: string, mitigationId: string, input: MitigationInput) => simplePutCall(
  `${actionMitigationsUri(actionId)}/${mitigationId}`,
  input,
);

export const deleteActionMitigation = (actionId: string, mitigationId: string) => simpleDelCall(`${actionMitigationsUri(actionId)}/${mitigationId}`);

export const fetchInjectMitigations = (injectId: string) => simpleCall(injectMitigationsUri(injectId));

export const addInjectMitigation = (injectId: string, input: MitigationInput) => simplePostCall(injectMitigationsUri(injectId), input);

export const updateInjectMitigation = (injectId: string, mitigationId: string, input: MitigationInput) => simplePutCall(
  `${injectMitigationsUri(injectId)}/${mitigationId}`,
  input,
);

export const deleteInjectMitigation = (injectId: string, mitigationId: string) => simpleDelCall(`${injectMitigationsUri(injectId)}/${mitigationId}`);
