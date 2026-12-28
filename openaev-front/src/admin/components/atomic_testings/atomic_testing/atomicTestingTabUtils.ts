import { type InjectResultOverviewOutput } from '../../../../utils/api-types';
import { externalContractTypesWithFindings } from '../../../../utils/injector_contract/InjectorContractUtils';
import { isPreventionNotMet } from '../../mitigations/mitigationUtils';

/** A payload or a scan injector: an action that tests a system, not a person, so it has findings. */
export const hasTechnicalAction = (injectResultOverview: InjectResultOverviewOutput) => (
  !!injectResultOverview.inject_injector_contract?.injector_contract_payload
  || externalContractTypesWithFindings.includes(injectResultOverview.inject_type ?? '')
);

/** Mitigations reduce the risk of what got through: a technical action whose prevention was not met. */
export const hasMitigationTab = (injectResultOverview: InjectResultOverviewOutput) => (
  hasTechnicalAction(injectResultOverview) && isPreventionNotMet(injectResultOverview.inject_expectation_results)
);
