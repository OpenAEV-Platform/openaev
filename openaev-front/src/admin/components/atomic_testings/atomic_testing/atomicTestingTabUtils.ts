import { type InjectResultOverviewOutput } from '../../../../utils/api-types';
import { externalContractTypesWithFindings } from '../../../../utils/injector_contract/InjectorContractUtils';

/** A payload or a scan injector: an action that tests a system, not a person, so it has findings and a remediation. */
export const hasTechnicalAction = (injectResultOverview: InjectResultOverviewOutput) => (
  !!injectResultOverview.inject_injector_contract?.injector_contract_payload
  || externalContractTypesWithFindings.includes(injectResultOverview.inject_type ?? '')
);
