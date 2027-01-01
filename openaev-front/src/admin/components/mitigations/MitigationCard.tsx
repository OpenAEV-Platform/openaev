import { Alert, Button, Chip, Link, Paper, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';

import { type AttackPatternHelper } from '../../../actions/attack_patterns/attackpattern-helper';
import AttackPatternChip from '../../../components/AttackPatternChip';
import { useFormatter } from '../../../components/i18n';
import { useHelper } from '../../../store';
import { type AttackPattern, type MitigationOutput } from '../../../utils/api-types';
import { humanizeEnum } from '../assets/asset-categories';
import GuidanceContentView from '../remediations/GuidanceContentView';
import RemediationAuthorChip from '../remediations/RemediationAuthorChip';
import { CONTROL_TYPE_LABEL } from './mitigationUtils';

interface Props {
  mitigation: MitigationOutput;
  onEdit?: () => void;
  onDelete?: () => void;
}

// Collector sources may be anything: only web addresses become links.
const isWebUrl = (url?: string): url is string => !!url && /^https?:\/\//i.test(url);

const MitigationCard = ({ mitigation, onEdit, onDelete }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const { attackPatternsMap }: { attackPatternsMap: Record<string, AttackPattern | undefined> } = useHelper(
    (helper: AttackPatternHelper) => ({ attackPatternsMap: helper.getAttackPatternsMap() }),
  );

  const details = mitigation.mitigation_details;
  const attackPatterns = (mitigation.mitigation_attack_patterns ?? [])
    .map(id => attackPatternsMap[id])
    .filter((attackPattern): attackPattern is AttackPattern => !!attackPattern);
  const fromCollector = mitigation.mitigation_type === 'COLLECTOR';
  const environment = [
    mitigation.mitigation_platform,
    mitigation.mitigation_architecture,
    mitigation.mitigation_privilege && t(humanizeEnum(mitigation.mitigation_privilege)),
    mitigation.mitigation_os_version,
  ].filter((value): value is string => !!value);

  const row = {
    display: 'flex',
    flexWrap: 'wrap',
    alignItems: 'center',
    gap: theme.spacing(1),
  } as const;

  return (
    <div style={{
      display: 'grid',
      gridTemplateColumns: 'minmax(0, 1fr)',
    }}
    >
      <Paper
        padding={16}
        title={mitigation.mitigation_name}
        action={(onEdit || onDelete) && (
          <div style={row}>
            {onEdit && <Button size="sm" priority="secondary" onClick={onEdit}>{t('Edit')}</Button>}
            {onDelete && <Button size="sm" variant="destructive" priority="secondary" onClick={onDelete}>{t('Delete')}</Button>}
          </div>
        )}
        style={{
          display: 'flex',
          flexDirection: 'column',
          gap: theme.spacing(2),
        }}
      >
        <div style={row}>
          {mitigation.mitigation_control_type && <Chip label={t(CONTROL_TYPE_LABEL[mitigation.mitigation_control_type])} />}
          {environment.map(value => <Chip key={value} label={value} />)}
          {mitigation.mitigation_author && <RemediationAuthorChip author={mitigation.mitigation_author} />}
          {mitigation.mitigation_type === 'INJECT' && <Chip severity="info" label={t('Written for this result')} />}
          {details?.mitigation_rule_level && <Chip label={t('Rule level: {level}', { level: details.mitigation_rule_level })} />}
          {details?.mitigation_rule_status && <Chip label={t('Status: {status}', { status: details.mitigation_rule_status })} />}
        </div>
        {attackPatterns.length > 0 && (
          <div style={row}>
            {attackPatterns.map(attackPattern => <AttackPatternChip key={attackPattern.attack_pattern_id} attackPattern={attackPattern} />)}
          </div>
        )}
        {mitigation.mitigation_outdated && (
          <Alert
            severity="warning"
            title={t('The action changed after this mitigation was written.')}
            description={t('Check that it still applies before using it.')}
          />
        )}
        {!fromCollector && <Alert severity="warning" title={t('Verify this mitigation against your environment before applying it.')} />}
        {mitigation.mitigation_description && <Text variant="content-base">{mitigation.mitigation_description}</Text>}
        <GuidanceContentView content={mitigation.mitigation_content} />
        {(details?.mitigation_source_author || details?.mitigation_source_license || isWebUrl(details?.mitigation_source_url)) && (
          <div style={row}>
            {details?.mitigation_source_author && (
              <Text variant="content-compact" className="text-default-secondary">
                {t('Author: {author}', { author: details.mitigation_source_author })}
              </Text>
            )}
            {details?.mitigation_source_license && (
              <Text variant="content-compact" className="text-default-secondary">
                {t('License: {license}', { license: details.mitigation_source_license })}
              </Text>
            )}
            {isWebUrl(details?.mitigation_source_url) && (
              <Link href={details.mitigation_source_url} external target="_blank" rel="noopener noreferrer">
                {t('View the source')}
              </Link>
            )}
          </div>
        )}
      </Paper>
    </div>
  );
};

export default MitigationCard;
