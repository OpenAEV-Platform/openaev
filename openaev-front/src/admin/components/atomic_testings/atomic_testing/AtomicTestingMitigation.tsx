import { useCallback, useContext, useEffect, useState } from 'react';

import { postDetectionRemediationAIRulesByInject } from '../../../../actions/detection-remediation/detectionremediation-action';
import { fetchPayloadDetectionRemediationsByInject } from '../../../../actions/injects/inject-action';
import {
  addInjectMitigation,
  deleteInjectMitigation,
  fetchInjectMitigations,
  fetchMitigationVendors,
  updateInjectMitigation,
} from '../../../../actions/mitigations/mitigation-actions';
import Loader from '../../../../components/Loader';
import { isAiEligibleSecurityPlatformName } from '../../../../constants/Entities';
import {
  type DetectionRemediationOutput,
  type MitigationOutput,
  type SecurityPlatformSimpleOutput,
} from '../../../../utils/api-types';
import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import { PermissionsContext } from '../../common/Context';
import DetectionRuleCard from '../../mitigations/DetectionRuleCard';
import MitigationPanel, { type Vendor } from '../../mitigations/MitigationPanel';
import { withoutReplacedTemplates } from '../../mitigations/mitigationUtils';
import useMitigationEditor from '../../mitigations/useMitigationEditor';
import DetectionRemediationUseAriane from '../../threat_arsenal/form/DetectionRemediationUseAriane';
import { InjectResultOverviewOutputContext } from '../InjectResultOverviewOutputContext';

// The vendors of the deployed collectors, then the platforms that only have a detection rule written before
// mitigations existed, so that no rule disappears.
const withRuleVendors = (vendors: Vendor[], rules: DetectionRemediationOutput[]): Vendor[] => {
  const ids = new Set(vendors.map(vendor => vendor.asset_id));
  const ruleVendors = rules
    .filter(rule => rule.detection_remediation_values?.trim() && !ids.has(rule.detection_remediation_security_platform))
    .map(rule => ({
      asset_id: rule.detection_remediation_security_platform,
      asset_name: rule.detection_remediation_security_platform_name ?? '',
    }));
  return [...vendors, ...ruleVendors];
};

const AtomicTestingMitigation = () => {
  const { injectResultOverviewOutput } = useContext(InjectResultOverviewOutputContext);
  const { permissions } = useContext(PermissionsContext);
  const ability = useAbility();
  const { isValidated } = useEnterpriseEdition();
  const injectId = injectResultOverviewOutput?.inject_id ?? '';
  // A simulation gives its permissions through the context; an atomic testing is its own resource.
  const canManage = permissions.canManage
    || ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT)
    || ability.can(ACTIONS.MANAGE, SUBJECTS.RESOURCE, injectId);

  const [mitigations, setMitigations] = useState<MitigationOutput[]>([]);
  const [vendors, setVendors] = useState<SecurityPlatformSimpleOutput[]>([]);
  const [rules, setRules] = useState<DetectionRemediationOutput[]>([]);
  const [loading, setLoading] = useState(true);

  const loadMitigations = useCallback(() => fetchInjectMitigations(injectId)
    .then(({ data }: { data: MitigationOutput[] }) => setMitigations(withoutReplacedTemplates(data))), [injectId]);
  const loadRules = useCallback(() => fetchPayloadDetectionRemediationsByInject(injectId)
    .then(({ data }: { data: DetectionRemediationOutput[] }) => setRules(data)), [injectId]);

  useEffect(() => {
    // Vendors and detection rules are Enterprise Edition: without a license only the generic mitigations load.
    const loads: Promise<unknown>[] = [loadMitigations()];
    if (isValidated) {
      loads.push(fetchMitigationVendors().then(({ data }: { data: SecurityPlatformSimpleOutput[] }) => setVendors(data)), loadRules());
    }
    Promise.all(loads).finally(() => setLoading(false));
  }, [loadMitigations, loadRules, isValidated]);

  const { edition, dialogs } = useMitigationEditor({
    // A template of the action is never changed from a result: the edit is written for this result and replaces it.
    save: (input, edited) => (edited?.mitigation_type === 'INJECT'
      ? updateInjectMitigation(injectId, edited.mitigation_id, input)
      : addInjectMitigation(injectId, input)),
    remove: mitigation => deleteInjectMitigation(injectId, mitigation.mitigation_id),
    isDeletable: mitigation => mitigation.mitigation_type === 'INJECT',
    onChanged: loadMitigations,
  });

  const renderDetectionRule = (vendor: Vendor) => {
    const rule = rules.find(candidate => candidate.detection_remediation_security_platform === vendor.asset_id);
    const canGenerate = isAiEligibleSecurityPlatformName(vendor.asset_name);
    if (!rule?.detection_remediation_values?.trim() && !canGenerate) {
      return null;
    }
    return (
      <DetectionRuleCard
        content={rule?.detection_remediation_values}
        author={rule?.detection_remediation_author_rule}
        action={canGenerate && (
          <DetectionRemediationUseAriane
            securityPlatformId={vendor.asset_id}
            securityPlatformName={vendor.asset_name}
            detectionRemediationContent={rule?.detection_remediation_values}
            onSubmit={agentSlug => postDetectionRemediationAIRulesByInject(injectId, vendor.asset_id, agentSlug).then(loadRules)}
          />
        )}
      />
    );
  };

  if (loading) {
    return <Loader variant="inElement" />;
  }

  return (
    <>
      <MitigationPanel
        mitigations={mitigations}
        vendors={withRuleVendors(vendors, rules)}
        renderDetectionRule={renderDetectionRule}
        edition={canManage && isValidated ? edition : undefined}
      />
      {dialogs}
    </>
  );
};

export default AtomicTestingMitigation;
