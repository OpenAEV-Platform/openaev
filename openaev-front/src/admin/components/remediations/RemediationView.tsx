import { Alert, Chip, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';

import { criticalitySeverity } from '../../../components/criticalityColor';
import { useFormatter } from '../../../components/i18n';
import { type ThreatArsenalRemediationOutput } from '../../../utils/api-types';
import { humanizeEnum } from '../assets/asset-categories';
import GuidanceContentView from './GuidanceContentView';
import RemediationAuthorChip from './RemediationAuthorChip';

interface Props { remediation: ThreatArsenalRemediationOutput }

const RemediationView = ({ remediation }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const noPatch = remediation.threat_arsenal_remediation_patch_status === 'NO_PATCH';
  const criticality = remediation.threat_arsenal_remediation_base_criticality;

  const row = {
    display: 'flex',
    flexWrap: 'wrap',
    alignItems: 'center',
    gap: theme.spacing(1),
  } as const;

  return (
    <div style={{
      display: 'flex',
      flexDirection: 'column',
      gap: theme.spacing(2),
    }}
    >
      <Text variant="title-sm" as="h3" style={{ margin: 0 }}>{remediation.threat_arsenal_remediation_title}</Text>
      <div style={row}>
        <Chip label={noPatch ? t('No patch') : t('Patch')} />
        {criticality !== 'UNKNOWN' && (
          <Chip severity={criticalitySeverity(criticality)} label={t('Criticality: {criticality}', { criticality: t(humanizeEnum(criticality)) })} />
        )}
        <RemediationAuthorChip author={remediation.threat_arsenal_remediation_author} />
      </div>
      {remediation.threat_arsenal_remediation_outdated && (
        <Alert
          severity="warning"
          title={t('The action changed after this remediation was written.')}
          description={t('Check that it still applies before using it.')}
        />
      )}
      {noPatch ? (
        <Alert
          severity="info"
          title={t('There is no patch or fix for this action.')}
          description={remediation.threat_arsenal_remediation_no_patch_reason}
        />
      ) : (
        <Alert severity="warning" title={t('Verify this remediation against your environment before applying it.')} />
      )}
      <GuidanceContentView content={remediation.threat_arsenal_remediation_content} />
    </div>
  );
};

export default RemediationView;
