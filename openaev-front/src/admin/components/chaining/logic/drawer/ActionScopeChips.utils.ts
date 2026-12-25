import type { WorkflowScopeRuleOutput } from '../../../../../utils/api-types';
import { isIp, isIpSubnet, type ScopeCsvRule, type ScopeCsvType } from '../../scope-rules-csv';

// Rules typed in by hand or imported from a CSV hold a raw IP, subnet or domain (every other source
// references an entity: asset, asset group, team, player, security platform).
const isManualRule = (rule: WorkflowScopeRuleOutput) => rule.workflow_scope_rule_source === 'MANUAL'
  || rule.workflow_scope_rule_source === 'CSV';

// Same order as the backend (WorkflowService.resolveValueTypeFromString): subnet, then IP, else domain.
const manualTargetType = (value: string): ScopeCsvType => {
  if (isIpSubnet(value)) return 'IP_SUBNET';
  if (isIp(value)) return 'IP';
  return 'DOMAIN';
};

const manualRuleValues = (rules: WorkflowScopeRuleOutput[], mode: WorkflowScopeRuleOutput['workflow_scope_rule_selected_mode']) => rules
  .filter(rule => rule.workflow_scope_rule_selected_mode === mode && isManualRule(rule))
  .map(rule => rule.workflow_scope_rule_value?.trim() ?? '')
  .filter(value => value !== '');

/**
 * Allowlisted domain / IP / subnet scope rules minus the exactly denylisted values: the targets an
 * external injector receives from the scope at execution (subnets are expanded by the engine).
 */
export const getValidManualTargets = (rules: WorkflowScopeRuleOutput[] = []): ScopeCsvRule[] => {
  const denied = new Set(manualRuleValues(rules, 'DENYLIST'));
  return [...new Set(manualRuleValues(rules, 'ALLOWLIST'))]
    .filter(value => !denied.has(value))
    .map(value => ({
      type: manualTargetType(value),
      value,
    }));
};
