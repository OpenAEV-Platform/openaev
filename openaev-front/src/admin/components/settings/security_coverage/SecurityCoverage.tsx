import { Alert, Paper, Switch, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import { useEffect, useState } from 'react';

import { fetchSecurityCoverageSettings, updateSecurityCoverageSettings } from '../../../../actions/settings/tenant-settings-action';
import Breadcrumbs from '../../../../components/Breadcrumbs';
import { useFormatter } from '../../../../components/i18n';
import type { SecurityCoverageSettingsOutput } from '../../../../utils/api-types';
import { notifyErrorHandler } from '../../../../utils/error/errorHandlerUtil';
import useEnterpriseEdition from '../../../../utils/hooks/useEnterpriseEdition';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import EnterpriseEditionButton from '../../common/entreprise_edition/EnterpriseEditionButton';
import { SETTINGS_LABEL } from '../../nav/config/settings.config';
import CustomizationMenu from '../CustomizationMenu';

const SecurityCoverage = () => {
  const { t } = useFormatter();
  const theme = useTheme();
  const ability = useAbility();
  const { isValidated: isEnterpriseEdition } = useEnterpriseEdition();
  const canManage = ability.can(ACTIONS.MANAGE, SUBJECTS.TENANT_SETTINGS);

  const [requireSocApproval, setRequireSocApproval] = useState(false);
  const [pending, setPending] = useState(true);
  const [settingsCallError, setSettingsCallError] = useState(false);

  useEffect(() => {
    let current = true;
    setPending(true);
    fetchSecurityCoverageSettings().then((response: { data: SecurityCoverageSettingsOutput }) => {
      if (current) {
        setRequireSocApproval(response.data.security_coverage_require_soc_approval);
        setSettingsCallError(false);
      }
    }).catch((error) => {
      setSettingsCallError(true);
      notifyErrorHandler(error);
    }).finally(() => setPending(false));
    return () => {
      current = false;
    };
  }, [isEnterpriseEdition]);

  const toggle = (checked: boolean) => {
    setPending(true);
    updateSecurityCoverageSettings({ security_coverage_require_soc_approval: checked })
      .then((response: { data: SecurityCoverageSettingsOutput }) => {
        setRequireSocApproval(response.data.security_coverage_require_soc_approval);
      })
      .catch((error) => {
        notifyErrorHandler(error);
      })
      .finally(() => setPending(false));
  };

  return (
    <div style={{ display: 'flex' }}>
      <div style={{
        flexGrow: 1,
        minWidth: 0,
        display: 'flex',
        flexDirection: 'column',
        gap: theme.spacing(2),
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
            gap: theme.spacing(2),
          }}
          >
            <Text variant="content-compact" className="text-default-secondary">
              {t('Every scenario created from an OpenCTI Security Coverage follows this rule. A change only applies to the scenarios created afterwards.')}
            </Text>
            <div style={{
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              gap: theme.spacing(2),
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
                disabled={!isEnterpriseEdition || !canManage || pending || settingsCallError}
                onCheckedChange={checked => toggle(checked === true)}
                aria-label={t('Require SOC approval for scenarios from OpenCTI Security Coverages')}
              />
            </div>
            <Alert
              severity="warning"
              title={t('Enterprise Edition. If the license expires, the rule no longer applies: new scenarios start automatically, waiting ones stay waiting, and this page becomes read-only.')}
            />
          </div>
        </Paper>
      </div>
      <CustomizationMenu />
    </div>
  );
};

export default SecurityCoverage;
