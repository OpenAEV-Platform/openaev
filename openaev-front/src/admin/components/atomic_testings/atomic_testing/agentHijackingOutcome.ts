import { type ExpectationOutcome } from './useInjectResultPolling';

// Result labels of an agent hijacking expectation: not executed means the agent resisted
const OUTCOME_BY_LABEL: Record<string, ExpectationOutcome> = {
  'Not Executed': 'success',
  'Partially Executed': 'failure',
  'Executed': 'failure',
};

const toAgentHijackingOutcome = (label: string | undefined | null): ExpectationOutcome | undefined => (label ? OUTCOME_BY_LABEL[label] : undefined);

export default toAgentHijackingOutcome;
