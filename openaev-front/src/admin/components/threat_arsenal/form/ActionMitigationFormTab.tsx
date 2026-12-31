import { Paper } from '@filigran/design-system';
import { useCallback, useEffect, useState } from 'react';
import { useFormContext, useWatch } from 'react-hook-form';

import { type SecurityPlatformHelper } from '../../../../actions/assets/asset-helper';
import { fetchSecurityPlatforms } from '../../../../actions/assets/securityPlatform-actions';
import {
  addActionMitigation,
  deleteActionMitigation,
  fetchActionMitigations,
  fetchMitigationVendors,
  updateActionMitigation,
} from '../../../../actions/mitigations/mitigation-actions';
import { fetchSecurityPlatformsForActionRemediation } from '../../../../actions/threat_arsenals/threatArsenal-actions';
import Empty from '../../../../components/Empty';
import { useFormatter } from '../../../../components/i18n';
import Loader from '../../../../components/Loader';
import { useHelper } from '../../../../store';
import { type MitigationOutput, type SecurityPlatform, type SecurityPlatformSimpleOutput } from '../../../../utils/api-types';
import { useAppDispatch } from '../../../../utils/hooks';
import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import DetectionRuleCard from '../../mitigations/DetectionRuleCard';
import MitigationPanel from '../../mitigations/MitigationPanel';
import { hasDetectionRuleCard, type Vendor } from '../../mitigations/mitigationUtils';
import useMitigationEditor from '../../mitigations/useMitigationEditor';
import { type DetectionRemediationForm } from '../../payloads/utils/payloadFormToPayloadInput';
import useDetectionRuleGeneration from '../hook/useDetectionRuleGeneration';

interface Props {
  // Mitigations are saved on their own: the action must exist first.
  actionId?: string;
  isValidForm: boolean;
}

const ActionMitigationFormTab = ({ actionId, isValidForm }: Props) => {
  const { t } = useFormatter();
  const dispatch = useAppDispatch();
  const ability = useAbility();
  const { isValidated } = useEnterpriseEdition();
  const { control, setValue, getValues } = useFormContext();
  const { generate } = useDetectionRuleGeneration();
  // The detection rules written before mitigations existed, keyed by security platform (#10575 moves them).
  const rules: Record<string, DetectionRemediationForm | undefined> = useWatch({
    control,
    name: 'remediations',
  }) ?? {};
  const { securityPlatforms }: { securityPlatforms: SecurityPlatform[] } = useHelper(
    (helper: SecurityPlatformHelper) => ({ securityPlatforms: helper.getSecurityPlatforms() }),
  );

  const actionType: string | undefined = useWatch({
    control,
    name: 'action_type',
  });

  const [mitigations, setMitigations] = useState<MitigationOutput[]>([]);
  const [vendors, setVendors] = useState<SecurityPlatformSimpleOutput[]>([]);
  const [loading, setLoading] = useState(true);

  const loadMitigations = useCallback(() => (actionId
    ? fetchActionMitigations(actionId).then(({ data }: { data: MitigationOutput[] }) => setMitigations(data))
    : Promise.resolve()), [actionId]);

  useEffect(() => {
    // Vendors are Enterprise Edition: without a license only the generic mitigations load.
    const loads: Promise<unknown>[] = [loadMitigations()];
    if (isValidated) {
      loads.push(fetchMitigationVendors().then(({ data }: { data: SecurityPlatformSimpleOutput[] }) => setVendors(data)));
      if (ability.can(ACTIONS.ACCESS, SUBJECTS.SECURITY_PLATFORMS)) {
        loads.push(dispatch(fetchSecurityPlatforms()));
      } else if (actionId) {
        loads.push(dispatch(fetchSecurityPlatformsForActionRemediation(actionId)));
      }
    }
    Promise.all(loads).finally(() => setLoading(false));
  }, [loadMitigations, isValidated, actionId]);

  const { edition, dialogs } = useMitigationEditor({
    save: (input, edited) => (edited
      ? updateActionMitigation(actionId ?? '', edited.mitigation_id, input)
      : addActionMitigation(actionId ?? '', input)),
    remove: mitigation => deleteActionMitigation(actionId ?? '', mitigation.mitigation_id),
    isDeletable: mitigation => mitigation.mitigation_type === 'ACTION',
    onChanged: loadMitigations,
  });

  if (!actionId) {
    return (
      <Paper padding={24}>
        <Empty message={t('Create the action first, then add its mitigations.')} />
      </Paper>
    );
  }

  if (loading) {
    return <Loader variant="inElement" />;
  }

  // The vendors of the deployed collectors, then the platforms that only have a detection rule, so that no
  // rule disappears.
  const vendorIds = new Set(vendors.map(vendor => vendor.asset_id));
  const ruleVendors: Vendor[] = securityPlatforms.filter(platform => !vendorIds.has(platform.asset_id) && rules[platform.asset_id]?.content?.trim());

  return (
    <>
      <MitigationPanel
        mitigations={mitigations}
        vendors={[...vendors, ...ruleVendors]}
        renderDetectionRule={(vendor) => {
          const rule = rules[vendor.asset_id];
          return hasDetectionRuleCard(vendor, rule?.content) && (
            <DetectionRuleCard
              vendor={vendor}
              content={rule?.content}
              author={rule?.author_rule}
              // The rule is part of the action: it is saved with it.
              onGenerate={agentSlug => generate(vendor.asset_id, agentSlug).then(content => setValue(
                `remediations.${vendor.asset_id}`,
                {
                  ...getValues(`remediations.${vendor.asset_id}`),
                  content,
                  author_rule: 'AI',
                },
                { shouldDirty: true },
              ))}
              payloadType={actionType}
              isValidForm={isValidForm}
            />
          );
        }}
        edition={isValidated ? edition : undefined}
      />
      {dialogs}
    </>
  );
};

export default ActionMitigationFormTab;
