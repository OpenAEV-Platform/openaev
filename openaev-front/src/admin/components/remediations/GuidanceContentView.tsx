import { Accordion, AccordionContent, AccordionItem, AccordionTrigger, Link, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';

import { useFormatter } from '../../../components/i18n';
import { type GuidanceContent } from '../../../utils/api-types';
import GuidanceCode from './GuidanceCode';
import RemediationSteps from './RemediationSteps';

interface Props { content: GuidanceContent }

// References may be written by XTM One or a collector: only web addresses become links.
const isWebUrl = (url?: string): url is string => !!url && /^https?:\/\//i.test(url);

const GuidanceContentView = ({ content }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();

  const steps = content.guidance_steps ?? [];
  const rules = (content.guidance_rules ?? []).filter(rule => rule.rule_content);
  const prerequisites = content.guidance_prerequisites ?? [];
  const references = content.guidance_references ?? [];
  const impact = content.guidance_impact;
  const rollback = content.guidance_rollback;

  return (
    <>
      {content.guidance_summary && (
        <Text variant="content-base">{content.guidance_summary}</Text>
      )}
      {steps.length > 0 && <RemediationSteps steps={steps} />}
      {rules.map((rule, index) => (
        // Rules have no id: their order is their identity.
        <div
          key={index}
          style={{
            display: 'flex',
            flexDirection: 'column',
            gap: theme.spacing(1),
          }}
        >
          {rule.rule_language && <Text variant="content-compact" className="text-default-secondary">{rule.rule_language}</Text>}
          <GuidanceCode>{rule.rule_content}</GuidanceCode>
        </div>
      ))}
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
                <ul style={{ margin: 0 }}>
                  {impact && <li><Text variant="content-base">{t('Impact: {impact}', { impact })}</Text></li>}
                  {rollback && <li><Text variant="content-base">{t('Rollback: {rollback}', { rollback })}</Text></li>}
                </ul>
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
    </>
  );
};

export default GuidanceContentView;
