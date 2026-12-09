import { Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { Box } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { type FunctionComponent, type MouseEvent, type ReactNode } from 'react';

import { type CounterpartAnswer } from './counterpartStore';

// Width of the mark slot a row keeps when its siblings may carry a mark, so the controls after it
// stay in one column whether this row matches or not.
const ROW_MARK_SLOT_WIDTH = 24;

interface CounterpartRowMarkProps {
  /** The counterpart answer, source link already applied (withSourceLink). */
  answer: CounterpartAnswer;
  /** The translated action the mark names ("Open in OpenCTI", "Investigate in OpenCTI"). */
  label: string;
  /** The 16 px product glyph in its found colour. */
  mark: ReactNode;
  /** The product's match preview, shown in the tooltip. */
  preview: ReactNode;
  /** The mark's test id; its reserved slot is `${testId}-slot`. */
  testId: string;
  reserveSlot?: boolean;
}

/**
 * The one list-row mark of the cross-platform pivots (contract v3, rule 6), every product drawn
 * through it (XtmOneRowMark, OpenCtiRowMark, OpenCrqRowMark): the 16 px product mark linking to
 * the counterpart, only when it is found; nothing on the row otherwise (Sam, 22 Nov 2026: connected
 * and not found shows nothing, never an error state on a list).
 * With reserveSlot, a row keeps a slot of the mark's width while the answer loads or the product
 * is unavailable; a row without a counterpart, or of a deployment not connected, keeps nothing.
 */
const CounterpartRowMark: FunctionComponent<CounterpartRowMarkProps> = ({
  answer,
  label,
  mark,
  preview,
  testId,
  reserveSlot = false,
}) => {
  const theme = useTheme();
  const slot = (content: ReactNode) => (
    <span
      data-testid={`${testId}-slot`}
      style={{
        display: 'inline-flex',
        justifyContent: 'center',
        alignItems: 'center',
        width: ROW_MARK_SLOT_WIDTH,
        flexShrink: 0,
      }}
    >
      {content}
    </span>
  );
  if (answer.state !== 'match') {
    // Connected and not found, or not connected: nothing, not even an empty slot.
    return reserveSlot && (answer.state === 'loading' || answer.state === 'unavailable') ? slot(null) : null;
  }
  const link = (
    <Tooltip>
      <TooltipTrigger asChild>
        <Box
          component="a"
          href={answer.counterpart?.counterpart_url}
          target="_blank"
          rel="noopener noreferrer"
          aria-label={label}
          onClick={(e: MouseEvent) => e.stopPropagation()}
          data-testid={testId}
          sx={{
            'display': 'inline-flex',
            'borderRadius': '2px',
            // The OpenAEV global :focus reset removes the outline: a keyboard user still sees the mark.
            '&:focus-visible': {
              outline: `2px solid ${theme.palette.primary.main}`,
              outlineOffset: '2px',
            },
          }}
        >
          {mark}
        </Box>
      </TooltipTrigger>
      <TooltipContent>{preview}</TooltipContent>
    </Tooltip>
  );
  return reserveSlot ? slot(link) : link;
};

export default CounterpartRowMark;
