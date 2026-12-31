import { generateFilterId } from '../../../components/common/queryable/filter/FilterUtils';
import { type Filter } from '../../../utils/api-types';

export const SECURITY_PLATFORMS_FIELD = 'base_security_platforms_side';

const OUTCOME_FIELDS = {
  SUCCESS: 'base_security_platforms_succeeded_side',
  FAILED: 'base_security_platforms_failed_side',
};

export type ExpectationOutcome = 'SUCCESS' | 'FAILED' | 'PENDING';

const filter = (key: string, values: string[], operator: Filter['operator']): Filter => ({
  id: generateFilterId(),
  key,
  mode: 'or',
  values,
  operator,
});

/**
 * Filters selecting the expectations of a scope with a given outcome. A security platform is judged
 * on its own results, any other scope on the global status of the expectation.
 */
const expectationOutcomeFilters = (
  scopeField: string,
  entityId: string,
  scopeOperator: Filter['operator'],
  outcome: Exclude<ExpectationOutcome, 'PENDING'>,
): Filter[] => {
  const scope = filter(scopeField, [entityId], scopeOperator);
  if (scopeField !== SECURITY_PLATFORMS_FIELD) {
    return [scope, filter('inject_expectation_status', [outcome], 'eq')];
  }
  return [scope, filter(OUTCOME_FIELDS[outcome], [entityId], 'contains')];
};

export default expectationOutcomeFilters;
