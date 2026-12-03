import { Box } from '@mui/material';
import { type FunctionComponent } from 'react';

import { computeStatusStyle } from '../../../../../utils/statusUtils';
import { tint } from '../../../../../utils/tint';
import PendingDots from '../PendingDots';
import pendingPulseSx from '../pendingPulseSx';

interface Props {
  label: string;
  status: string | undefined;
}

// Shared alpha-tinted status pill (same visual language as TraceStatusChip)
// so we do not restyle the shared ItemStatus component.
const StatusPill: FunctionComponent<Props> = ({ label, status }) => {
  const statusColor = computeStatusStyle(status).color;
  const isPending = status === 'PENDING';
  return (
    <Box
      component="span"
      sx={{
        ...(isPending ? pendingPulseSx : {}),
        display: 'inline-flex',
        alignItems: 'center',
        paddingInline: 1,
        paddingBlock: 0.25,
        borderRadius: 1,
        backgroundColor: tint(statusColor, 8),
        color: statusColor,
        // The design-system 1.13 chip look: the tone fill and a 1px hairline at 30% of the tone.
        border: `1px solid ${tint(statusColor, 30)}`,
        fontSize: 11,
        fontWeight: 700,
        letterSpacing: '0.04em',
        textTransform: 'uppercase',
        whiteSpace: 'nowrap',
      }}
    >
      {label}
      {isPending && <PendingDots />}
    </Box>
  );
};

export default StatusPill;
