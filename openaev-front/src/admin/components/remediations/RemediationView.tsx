import { Accordion, AccordionContent, AccordionItem, AccordionTrigger, Alert, Chip, Link, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';

import { criticalitySeverity } from '../../../components/criticalityColor';
import { useFormatter } from '../../../components/i18n';
import { type ThreatArsenalRemediationOutput } from '../../../utils/api-types';
import { humanizeEnum } from '../assets/asset-categories';
import RemediationAuthorChip from './RemediationAuthorChip';
import RemediationSteps from './RemediationSteps';

interface Props { remediation: ThreatArsenalRemediationOutput }

// References may be written by XTM One: only web addresses become links.
const isWebUrl = (url?: string): url is string => !!url && /^https?:\/\//i.test(url);

const RemediationView = ({ remediation }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const noPatch = remediation.threat_arsenal_remediation_patch_status === 'NO_PATCH';
  const criticality = remediation.threat_arsenal_remediation_base_criticality;
  const prerequisites = remediation.threat_arsenal_remediation_prerequisites;
  const references = remediation.threat_arsenal_remediation_references;
  const impact = remediation.threat_arsenal_remediation_impact;
  const rollback = remediation.threat_arsenal_remediation_rollback;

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
      {remediation.threat_arsenal_remediation_author === 'OUTDATED' && (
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
      {remediation.threat_arsenal_remediation_summary && (
        <Text variant="content-base">{remediation.threat_arsenal_remediation_summary}</Text>
      )}
      {remediation.threat_arsenal_remediation_steps.length > 0 && (
        <RemediationSteps steps={remediation.threat_arsenal_remediation_steps} />
      )}
      {(prerequisites.length > 0 || impact || rollback || references.length > 0) && (
        <Accordion type="multiple">
          {prerequisites.length > 0 && (
            <AccordionItem value="prerequisites">
              <AccordionTrigger>{t('Prerequisites')}</AccordionTrigger>
              <AccordionContent>
                <ul style={{ margin: 0 }}>
                  {prerequisites.map(prerequisite => (
                    <li key={prerequisite}><Text variant="content-base">{prerequisite}</Text></li>
                  ))}
                </ul>
              </AccordionContent>
            </AccordionItem>
          )}
          {(impact || rollback) && (
            <AccordionItem value="impact">
              <AccordionTrigger>{t('Impact and rollback')}</AccordionTrigger>
              <AccordionContent>
                {impact && <Text variant="content-base">{t('Impact: {impact}', { impact })}</Text>}
                {rollback && <Text variant="content-base">{t('Rollback: {rollback}', { rollback })}</Text>}
              </AccordionContent>
            </AccordionItem>
          )}
          {references.length > 0 && (
            <AccordionItem value="references">
              <AccordionTrigger>{t('References')}</AccordionTrigger>
              <AccordionContent>
                <ul style={{ margin: 0 }}>
                  {references.map(reference => (
                    <li key={reference.reference_url ?? reference.reference_label}>
                      {isWebUrl(reference.reference_url) ? (
                        <Link href={reference.reference_url} external target="_blank" rel="noopener noreferrer">
                          {reference.reference_label || reference.reference_url}
                        </Link>
                      ) : (
                        <Text variant="content-base">{reference.reference_label || reference.reference_url}</Text>
                      )}
                    </li>
                  ))}
                </ul>
              </AccordionContent>
            </AccordionItem>
          )}
        </Accordion>
      )}
    </div>
  );
};

export default RemediationView;
