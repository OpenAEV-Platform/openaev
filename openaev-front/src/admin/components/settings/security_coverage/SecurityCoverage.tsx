import { Alert, Button, Paper, Switch, Text } from '@filigran/design-system';
import { useEffect, useState } from 'react';

import { fetchSecurityCoverageSettings, updateSecurityCoverageSettings } from '../../../../actions/settings/tenant-settings-action';
import Breadcrumbs from '../../../../components/Breadcrumbs';
import { useFormatter } from '../../../../components/i18n';
import type { SecurityCoverageSettingsOutput } from '../../../../utils/api-types';
import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import EnterpriseEditionButton from '../../common/entreprise_edition/EnterpriseEditionButton';
import { SETTINGS_LABEL } from '../../nav/config/settings.config';
import CustomizationMenu from '../CustomizationMenu';

const SecurityCoverage = () => {
  const { t } = useFormatter();
  const ability = useAbility();
  const { isValidated: isEnterpriseEdition } = useEnterpriseEdition();
  const canManage = ability.can(ACTIONS.MANAGE, SUBJECTS.TENANT_SETTINGS);

  const [savedRequireSocApproval, setSavedRequireSocApproval] = useState(false);
  const [requireSocApproval, setRequireSocApproval] = useState(false);
  const [saving, setSaving] = useState(false);
  const editable = isEnterpriseEdition && canManage;

  const applySettings = (settings: SecurityCoverageSettingsOutput) => {
    setSavedRequireSocApproval(settings.security_coverage_require_soc_approval);
    setRequireSocApproval(settings.security_coverage_require_soc_approval);
  };

  useEffect(() => {
    fetchSecurityCoverageSettings().then((response: { data: SecurityCoverageSettingsOutput }) => applySettings(response.data));
  }, []);

  const save = () => {
    setSaving(true);
    updateSecurityCoverageSettings({ security_coverage_require_soc_approval: requireSocApproval })
      .then((response: { data: SecurityCoverageSettingsOutput }) => applySettings(response.data))
      .finally(() => setSaving(false));
  };

  return (
    <div style={{ display: 'flex' }}>
      <div style={{
        flexGrow: 1,
        minWidth: 0,
        display: 'flex',
        flexDirection: 'column',
        gap: 16,
      }}
      >
        <Breadcrumbs
          variant="list"
          elements={[{ label: t(SETTINGS_LABEL) }, { label: t('Customization') }, {
            label: t('Security Coverage'),
            current: true,
          }]}
        />
        {!isEnterpriseEdition && (
          <Alert
            severity="info"
            title={t('Requiring a SOC approval is an Enterprise Edition feature.')}
            action={<EnterpriseEditionButton />}
          />
        )}
        <Paper title={t('Scenarios from OpenCTI Security Coverages')} padding={16}>
          <div style={{
            display: 'flex',
            flexDirection: 'column',
            gap: 16,
          }}
          >
            <Text variant="content-compact" className="text-default-secondary">
              {t('Every scenario created from an OpenCTI Security Coverage follows this rule. A change only applies to the scenarios created afterwards.')}
            </Text>
            <div style={{
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              gap: 16,
            }}
            >
              <div>
                <Text variant="content-base-medium">
                  {t('Require SOC approval for scenarios from OpenCTI Security Coverages')}
                </Text>
                <Text variant="content-compact" className="text-default-secondary">
                  {t('When ON, these scenarios wait as Awaiting approval: their schedule is kept, but nothing runs until someone launches them.')}
                </Text>
              </div>
              <Switch
                checked={isEnterpriseEdition && requireSocApproval}
                disabled={!editable || saving}
                onCheckedChange={checked => setRequireSocApproval(checked === true)}
                aria-label={t('Require SOC approval for scenarios from OpenCTI Security Coverages')}
              />
            </div>
            <Alert
              severity="warning"
              title={t('Enterprise Edition. If the license expires, the rule no longer applies: new scenarios start automatically, waiting ones stay waiting, and this page becomes read-only.')}
            />
          </div>
        </Paper>
        {editable && (
          <div style={{
            display: 'flex',
            justifyContent: 'flex-end',
          }}
          >
            <Button
              onClick={save}
              disabled={saving || requireSocApproval === savedRequireSocApproval}
            >
              {t('Save')}
            </Button>
          </div>
        )}
      </div>
      <CustomizationMenu />
    </div>
  );
};

export default SecurityCoverage;
