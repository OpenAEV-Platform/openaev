import { Chip, type ChipSeverity, Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';

import { useFormatter } from '../../../components/i18n';
import { type GuidanceStep } from '../../../utils/api-types';

interface Props { steps: GuidanceStep[] }

const CHANGE_RISK: Record<NonNullable<GuidanceStep['step_change_risk']>, {
  label: string;
  severity: ChipSeverity;
}> = {
  LOW: {
    label: 'Change risk: Low',
    severity: 'low',
  },
  MEDIUM: {
    label: 'Change risk: Medium',
    severity: 'medium',
  },
  HIGH: {
    label: 'Change risk: High',
    severity: 'high',
  },
};

const RemediationSteps = ({ steps }: Props) => {
  const { t } = useFormatter();
  const theme = useTheme();

  return (
    <ol style={{
      display: 'flex',
      flexDirection: 'column',
      gap: theme.spacing(2),
      margin: 0,
      paddingLeft: theme.spacing(3),
    }}
    >
      {steps.map((step, index) => (
        // Steps have no id: their order is their identity.
        <li key={index}>
          <div style={{
            display: 'flex',
            flexDirection: 'column',
            gap: theme.spacing(1),
          }}
          >
            {step.step_title && <Text variant="content-base-bold">{step.step_title}</Text>}
            {step.step_change_risk && (
              <div style={{
                display: 'flex',
                flexWrap: 'wrap',
                alignItems: 'center',
                gap: theme.spacing(1),
              }}
              >
                <Chip label={t(CHANGE_RISK[step.step_change_risk].label)} severity={CHANGE_RISK[step.step_change_risk].severity} />
                {step.step_change_risk_reason && (
                  <Text variant="content-compact" className="text-default-secondary">{step.step_change_risk_reason}</Text>
                )}
              </div>
            )}
            {step.step_description && <Text variant="content-base">{step.step_description}</Text>}
            {step.step_command && (
              <pre style={{
                margin: 0,
                whiteSpace: 'pre-wrap',
                wordBreak: 'break-word',
              }}
              >
                <Text variant="content-code">{step.step_command}</Text>
              </pre>
            )}
          </div>
        </li>
      ))}
    </ol>
  );
};

export default RemediationSteps;
