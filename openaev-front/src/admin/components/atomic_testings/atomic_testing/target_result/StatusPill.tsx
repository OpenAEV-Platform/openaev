import { Box } from '@mui/material';
import { type FunctionComponent, type MouseEvent, useContext } from 'react';

import { useFormatter } from '../../../../../components/i18n';
import { computeStatusStyle } from '../../../../../utils/statusUtils';
import { tint } from '../../../../../utils/tint';
import CelebrationContext from '../CelebrationContext';
import MiniCelebration from '../MiniCelebration';
import PendingDots from '../PendingDots';
import pendingPulseSx from '../pendingPulseSx';
import { type ExpectationOutcome } from '../useInjectResultPolling';

interface Props {
  label: string;
  status: string | undefined;
  celebration?: ExpectationOutcome;
}

// Shared alpha-tinted status pill (same visual language as TraceStatusChip)
// so we do not restyle the shared ItemStatus component.
const StatusPill: FunctionComponent<Props> = ({ label, status, celebration }) => {
  const { t } = useFormatter();
  const { celebrate } = useContext(CelebrationContext);
  const statusColor = computeStatusStyle(status).color;
  const isPending = status === 'PENDING';
  const replay = celebration && celebrate ? () => celebrate(celebration) : undefined;
  return (
    <Box
      component={replay ? 'button' : 'span'}
      {...(replay && {
        'type': 'button',
        'aria-label': `${label} - ${t('Play the animation again')}`,
        'onClick': (event: MouseEvent) => {
          event.stopPropagation();
          replay();
        },
      })}
      sx={{
        ...(isPending ? pendingPulseSx : {}),
        display: 'inline-flex',
        alignItems: 'center',
        gap: celebration ? 0.75 : 0,
        paddingInline: 1,
        paddingBlock: 0.25,
        borderRadius: 1,
        backgroundColor: tint(statusColor, 8),
        color: statusColor,
        // The design-system 1.13 chip look: the tone fill and a 1px hairline at 30% of the tone.
        border: `1px solid ${tint(statusColor, 30)}`,
        fontFamily: 'inherit',
        fontSize: 11,
        fontWeight: 700,
        letterSpacing: '0.04em',
        textTransform: 'uppercase',
        whiteSpace: 'nowrap',
        ...(replay && {
          'cursor': 'pointer',
          '&:hover': { backgroundColor: tint(statusColor, 16) },
        }),
      }}
    >
      {celebration && <MiniCelebration outcome={celebration} />}
      {label}
      {isPending && <PendingDots />}
    </Box>
  );
};

export default StatusPill;
