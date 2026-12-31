import { describe, expect, it } from 'vitest';

import {
  collectorMitigationsBySource,
  hasDetectionRuleCard,
  isPreventionNotMet,
  vendorMitigations,
  withoutReplacedTemplates,
} from '../../../../admin/components/mitigations/mitigationUtils';
import { type ExpectationResultsByType, type MitigationOutput } from '../../../../utils/api-types';

const aMitigation = (id: string, overrides: Partial<MitigationOutput> = {}): MitigationOutput => ({
  mitigation_id: id,
  mitigation_name: id,
  mitigation_type: 'ACTION',
  mitigation_content: {},
  mitigation_updated_at: '2026-12-01T00:00:00Z',
  mitigation_security_platform: 'crowdstrike',
  mitigation_control_type: 'DETECTION',
  mitigation_platform: 'Windows',
  ...overrides,
});

const aResult = (type: ExpectationResultsByType['type'], avgResult: ExpectationResultsByType['avgResult']) => ({
  type,
  avgResult,
  distribution: [],
}) as ExpectationResultsByType;

describe('withoutReplacedTemplates', () => {
  it('given a mitigation written for the result should hide the action template it replaces', () => {
    // Arrange
    const template = aMitigation('template');
    const written = aMitigation('written', { mitigation_type: 'INJECT' });

    // Act
    const shown = withoutReplacedTemplates([written, template]);

    // Assert
    expect(shown.map(m => m.mitigation_id)).toEqual(['written']);
  });

  it('given a mitigation written for another environment should keep the action template', () => {
    // Arrange
    const template = aMitigation('template');
    const written = aMitigation('written', {
      mitigation_type: 'INJECT',
      mitigation_platform: 'Linux',
    });

    // Act
    const shown = withoutReplacedTemplates([written, template]);

    // Assert
    expect(shown.map(m => m.mitigation_id)).toEqual(['written', 'template']);
  });

  it('given a collector mitigation with the same need should keep it', () => {
    // Arrange
    const collector = aMitigation('collector', { mitigation_type: 'COLLECTOR' });
    const written = aMitigation('written', { mitigation_type: 'INJECT' });

    // Act
    const shown = withoutReplacedTemplates([written, collector]);

    // Assert
    expect(shown.map(m => m.mitigation_id)).toEqual(['written', 'collector']);
  });
});

describe('vendorMitigations', () => {
  it('given mitigations of several vendors should keep the written ones of this vendor', () => {
    // Arrange
    const mitigations = [
      aMitigation('crowdstrike-action'),
      aMitigation('crowdstrike-inject', { mitigation_type: 'INJECT' }),
      aMitigation('crowdstrike-collector', { mitigation_type: 'COLLECTOR' }),
      aMitigation('splunk-action', { mitigation_security_platform: 'splunk' }),
    ];

    // Act
    const shown = vendorMitigations(mitigations, 'crowdstrike');

    // Assert
    expect(shown.map(m => m.mitigation_id)).toEqual(['crowdstrike-action', 'crowdstrike-inject']);
  });
});

describe('collectorMitigationsBySource', () => {
  it('given collector mitigations should group them by collector in order of appearance', () => {
    // Arrange
    const mitigations = [
      aMitigation('sigma-1', {
        mitigation_type: 'COLLECTOR',
        mitigation_source: 'Sigma',
      }),
      aMitigation('mitre-1', {
        mitigation_type: 'COLLECTOR',
        mitigation_source: 'MITRE ATT&CK',
      }),
      aMitigation('sigma-2', {
        mitigation_type: 'COLLECTOR',
        mitigation_source: 'Sigma',
      }),
      aMitigation('no-source', { mitigation_type: 'COLLECTOR' }),
      aMitigation('action'),
    ];

    // Act
    const groups = collectorMitigationsBySource(mitigations);

    // Assert
    expect(groups.map(([source, list]) => [source, list.map(m => m.mitigation_id)])).toEqual([
      ['Sigma', ['sigma-1', 'sigma-2']],
      ['MITRE ATT&CK', ['mitre-1']],
      ['', ['no-source']],
    ]);
  });

  it('given rules of several levels should put the most severe first and keep the order of equal levels', () => {
    // Arrange
    const aRule = (id: string, level?: string) => aMitigation(id, {
      mitigation_type: 'COLLECTOR',
      mitigation_source: 'Sigma',
      mitigation_details: { mitigation_rule_level: level },
    });
    const mitigations = [
      aRule('no-level'),
      aRule('informational', 'informational'),
      aRule('medium-1', 'medium'),
      aRule('low', 'low'),
      aRule('critical', 'Critical'),
      aRule('medium-2', 'medium'),
      aRule('high', 'high'),
    ];

    // Act
    const [[, rules]] = collectorMitigationsBySource(mitigations);

    // Assert
    expect(rules.map(m => m.mitigation_id)).toEqual(
      ['critical', 'high', 'medium-1', 'medium-2', 'low', 'informational', 'no-level'],
    );
  });
});

describe('hasDetectionRuleCard', () => {
  it.each([
    ['Splunk ES', undefined, true],
    ['CrowdStrike Falcon', '', true],
    ['Microsoft Defender', '<p>rule</p>', true],
    ['Microsoft Defender', ' ', false],
    ['Microsoft Defender', undefined, false],
  ])('given vendor %s with rule %s should return %s', (name, content, expected) => {
    expect(hasDetectionRuleCard({
      asset_id: 'vendor',
      asset_name: name,
    }, content)).toBe(expected);
  });
});

describe('isPreventionNotMet', () => {
  it.each([
    ['FAILED', true],
    ['PARTIAL', true],
    ['SUCCESS', false],
    ['PENDING', false],
    ['UNKNOWN', false],
  ] as const)('given a prevention result %s should return %s', (avgResult, expected) => {
    expect(isPreventionNotMet([aResult('PREVENTION', avgResult)])).toBe(expected);
  });

  it('given a failed detection only should not count prevention as not met', () => {
    expect(isPreventionNotMet([aResult('DETECTION', 'FAILED'), aResult('PREVENTION', 'SUCCESS')])).toBe(false);
  });

  it('given no visible expectation should not count prevention as not met', () => {
    expect(isPreventionNotMet([])).toBe(false);
    expect(isPreventionNotMet(undefined)).toBe(false);
  });
});
