import { Paper, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import DOMPurify from 'dompurify';

import { useFormatter } from '../../../components/i18n';
import { isAiEligibleSecurityPlatformName } from '../../../constants/Entities';
import { type DetectionRemediationOutput } from '../../../utils/api-types';
import DetectionRemediationInfo from '../threat_arsenal/form/DetectionRemediationInfo';
import DetectionRemediationUseAriane from '../threat_arsenal/form/DetectionRemediationUseAriane';
import { type Vendor } from './mitigationUtils';

interface Props {
  vendor: Vendor;
  content?: string;
  author?: DetectionRemediationOutput['detection_remediation_author_rule'];
  onGenerate: (agentSlug?: string) => Promise<void>;
  payloadType?: string;
  // The action being edited has its required fields.
  isValidForm?: boolean;
}

// A detection rule written before mitigations existed: shown read only until it moves to mitigations (#10575).
const DetectionRuleCard = ({ vendor, content, author, onGenerate, payloadType, isValidForm }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();
  const rule = content?.trim();

  return (
    <div style={{
      display: 'grid',
      gridTemplateColumns: 'minmax(0, 1fr)',
    }}
    >
      <Paper
        padding={16}
        title={t('Detection Rule')}
        action={(
          <div style={{
            display: 'flex',
            alignItems: 'center',
            gap: theme.spacing(1),
          }}
          >
            {rule && author && <DetectionRemediationInfo author_rule={author} />}
            {isAiEligibleSecurityPlatformName(vendor.asset_name) && (
              <DetectionRemediationUseAriane
                securityPlatformId={vendor.asset_id}
                securityPlatformName={vendor.asset_name}
                payloadType={payloadType}
                detectionRemediationContent={content}
                onSubmit={onGenerate}
                isValidForm={isValidForm}
              />
            )}
          </div>
        )}
      >
        {rule ? (
          // The rule is stored as HTML by the rich text editor of the detection rules.
          <pre
            className="text-content-code"
            style={{
              fontFamily: 'var(--font-content-code), monospace',
              margin: 0,
              whiteSpace: 'pre-wrap',
              wordBreak: 'break-word',
            }}
            dangerouslySetInnerHTML={{ __html: DOMPurify.sanitize(rule.replace(/\n/g, '')) }}
          />
        ) : (
          <Text variant="content-base" className="text-default-secondary">{t('No detection rule available for this security platform yet.')}</Text>
        )}
      </Paper>
    </div>
  );
};

export default DetectionRuleCard;
