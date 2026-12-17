import { simpleCall, simplePostCall } from '../../utils/Action';
import { type ThreatArsenalActionUpdateInput } from '../../utils/api-types';

const fieldChangesUri = (actionId: string) => `/api/threat_arsenals/${actionId}/field-changes`;

/** What a version changes, field by field, compared with another version of the same payload; without one, everything is added. */
export const fetchThreatArsenalChanges = (actionId: string, comparedToActionId?: string) => simpleCall(
  fieldChangesUri(actionId),
  comparedToActionId ? { params: { compared_to: comparedToActionId } } : undefined,
  false,
);

/** Payload drafts: what the editor's content changes in the version, field by field, without saving. */
export const fetchThreatArsenalContentChanges = (actionId: string, input: ThreatArsenalActionUpdateInput) => simplePostCall(
  fieldChangesUri(actionId),
  input,
  undefined,
  false,
);
