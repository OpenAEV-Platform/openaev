import { describe, expect, it } from 'vitest';

import { getValidManualTargets } from '../../../../../../admin/components/chaining/logic/drawer/ActionScopeChips.utils';
import type { WorkflowScopeRuleOutput } from '../../../../../../utils/api-types';

const rule = (
  value: string,
  mode: WorkflowScopeRuleOutput['workflow_scope_rule_selected_mode'] = 'ALLOWLIST',
  source: WorkflowScopeRuleOutput['workflow_scope_rule_source'] = 'MANUAL',
): WorkflowScopeRuleOutput => ({
  workflow_scope_rule_selected_mode: mode,
  workflow_scope_rule_source: source,
  workflow_scope_rule_value: value,
});

describe('getValidManualTargets', () => {
  it('given_allowlistedDomainIpAndSubnet_should_typeEachTarget', () => {
    // Arrange
    const rules = [rule('filigran.io'), rule('10.0.0.5', 'ALLOWLIST', 'CSV'), rule('10.0.1.0/24')];

    // Act
    const targets = getValidManualTargets(rules);

    // Assert
    expect(targets).toEqual([
      {
        type: 'DOMAIN',
        value: 'filigran.io',
      },
      {
        type: 'IP',
        value: '10.0.0.5',
      },
      {
        type: 'IP_SUBNET',
        value: '10.0.1.0/24',
      },
    ]);
  });

  it('given_aDenylistedValue_should_excludeIt', () => {
    // Arrange
    const rules = [rule('filigran.io'), rule('example.com'), rule('example.com', 'DENYLIST')];

    // Act
    const targets = getValidManualTargets(rules);

    // Assert
    expect(targets.map(target => target.value)).toEqual(['filigran.io']);
  });

  it('given_assetRules_should_ignoreThem', () => {
    // Arrange: asset and asset-group rules are resolved by valid-assets, not here.
    const rules = [rule('asset-id', 'ALLOWLIST', 'ASSET'), rule('group-id', 'ALLOWLIST', 'ASSET_GROUP')];

    // Act + Assert
    expect(getValidManualTargets(rules)).toEqual([]);
  });
});
