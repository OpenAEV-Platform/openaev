import { Text } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import { useMemo } from 'react';

import { tint } from '../../../utils/tint';
import { diffRuns } from './textDiffRuns';

interface Props {
  text: string;
  // The text it is compared to: the words of `text` missing there are highlighted.
  other: string;
  // The "before" side of a before / after is grey, the "after" one normal; changed words get the same highlight.
  side?: 'before' | 'after';
  // 'compact' where it sits in a dense list; the code size otherwise.
  size?: 'compact' | 'base';
}

// A text with the words that differ from another text highlighted.
const TextDiff = ({ text, other, side, size = 'base' }: Props) => {
  const theme = useTheme();
  const runs = useMemo(() => diffRuns(text, other), [text, other]);
  const markStyle = {
    color: 'var(--text-default-primary)',
    background: tint('var(--color-feedback-neutral-secondary)', 30),
    borderRadius: 'var(--radius-sm)',
    padding: theme.spacing(0, 0.25),
  };
  return (
    <Text
      variant="content-code"
      style={{
        fontFamily: 'var(--font-content-code), monospace',
        whiteSpace: 'pre-wrap',
        overflowWrap: 'anywhere',
        ...(size === 'compact'
          ? {
              fontSize: 'var(--text-content-compact)',
              lineHeight: 'var(--leading-content-compact)',
            }
          : {}),
        ...(side === 'before' ? { color: 'var(--text-default-secondary)' } : {}),
      }}
    >
      {runs.map(({ token, changed }, index) => (changed ? <mark key={index} style={markStyle}>{token}</mark> : token))}
    </Text>
  );
};

export default TextDiff;
