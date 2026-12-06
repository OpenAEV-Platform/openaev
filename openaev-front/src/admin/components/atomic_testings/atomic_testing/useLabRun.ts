import type { LabRunHelper } from '../../../../actions/atomic_testings/lab-run-helper';
import { useHelper } from '../../../../store';
import type { InjectResultOverviewOutput, LabRunOutput } from '../../../../utils/api-types';
import { isFeatureEnabled } from '../../../../utils/utils';

export type LabRunStatus = LabRunOutput['lab_run_status'];

// The steps before the copy has a target: the page shows the lab being prepared.
export const PREPARING_STATUSES: LabRunStatus[] = ['CREATING', 'INSTALLING', 'WAITING_AGENTS'];

export const isPreparing = (labRun?: LabRunOutput) => labRun !== undefined && PREPARING_STATUSES.includes(labRun.lab_run_status);

// The copy has not executed yet: draft while its lab is prepared, then queued, executing, pending.
export const isInProgress = (injectResultOverview: InjectResultOverviewOutput) => {
  const status = injectResultOverview.inject_status?.status_name;
  return status === undefined || ['DRAFT', 'QUEUING', 'EXECUTING', 'PENDING'].includes(status);
};

// The lab run whose copy is this atomic testing (LAB preview feature), from the store: the page
// reads it once, the stream keeps it up to date. Undefined for an atomic testing on real assets.
const useLabRun = (injectId: string): LabRunOutput | undefined => {
  const isLabEnabled = isFeatureEnabled('LAB');
  const labRun = useHelper((helper: LabRunHelper) => helper.getLabRunOfInject(injectId));
  return isLabEnabled ? labRun : undefined;
};

export default useLabRun;
