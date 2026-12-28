import { type ExpectationResultsByType, type MitigationOutput } from '../../../utils/api-types';

// A template of the action and a mitigation written for one result answer the same need when they target
// the same vendor, control type and environment.
const needOf = (mitigation: MitigationOutput) => [
  mitigation.mitigation_security_platform,
  mitigation.mitigation_control_type,
  mitigation.mitigation_platform,
  mitigation.mitigation_architecture,
  mitigation.mitigation_privilege,
  mitigation.mitigation_os_version,
].join('|');

// On an inject result, a mitigation written for this result replaces the template of the action.
export const withoutReplacedTemplates = (mitigations: MitigationOutput[]): MitigationOutput[] => {
  const writtenForResult = new Set(mitigations.filter(mitigation => mitigation.mitigation_type === 'INJECT').map(needOf));
  return mitigations.filter(mitigation => mitigation.mitigation_type !== 'ACTION' || !writtenForResult.has(needOf(mitigation)));
};

export const vendorMitigations = (mitigations: MitigationOutput[], vendorId: string) => mitigations.filter(
  mitigation => mitigation.mitigation_type !== 'COLLECTOR' && mitigation.mitigation_security_platform === vendorId,
);

// Generic mitigations come from collectors (Sigma rules, MITRE ATT&CK mitigations), grouped by the collector.
export const collectorMitigationsBySource = (mitigations: MitigationOutput[]): [string, MitigationOutput[]][] => {
  const groups = new Map<string, MitigationOutput[]>();
  mitigations
    .filter(mitigation => mitigation.mitigation_type === 'COLLECTOR')
    .forEach((mitigation) => {
      const source = mitigation.mitigation_source ?? '';
      groups.set(source, [...(groups.get(source) ?? []), mitigation]);
    });
  return [...groups.entries()];
};

// Mitigations are for what got through: the prevention expectation failed on all or some targets. An
// expectation the user cannot see is not in the results, so it never counts as not met.
export const isPreventionNotMet = (results: ExpectationResultsByType[] = []) => results.some(
  result => result.type === 'PREVENTION' && (result.avgResult === 'FAILED' || result.avgResult === 'PARTIAL'),
);
