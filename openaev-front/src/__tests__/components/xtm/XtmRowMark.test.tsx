import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';

import { type CounterpartAnswer } from '../../../components/xtm/counterpartStore';
import CounterpartRowMark from '../../../components/xtm/XtmRowMark';

// The one list-row mark every product draws through (XtmOneRowMark, OpenCtiRowMark, OpenCrqRowMark):
// the per-product wrappers are covered by their own tests; this pins the shared contract once.
const answerOf = (state: CounterpartAnswer['state'], url?: string): CounterpartAnswer => ({
  state,
  counterpart: url ? { counterpart_url: url } : undefined,
} as CounterpartAnswer);

const renderMark = (answer: CounterpartAnswer, reserveSlot = false) => render(
  <ThemeProvider theme={createTheme()}>
    <TooltipProvider>
      <CounterpartRowMark
        answer={answer}
        label="Open in Product"
        mark={<span data-testid="glyph" />}
        preview={<span data-testid="preview" />}
        testId="row-mark"
        slotTestId="row-mark-slot"
        reserveSlot={reserveSlot}
      />
    </TooltipProvider>
  </ThemeProvider>,
);

describe('CounterpartRowMark', () => {
  afterEach(cleanup);

  it('links the found counterpart in a new tab, named by its label', () => {
    renderMark(answerOf('match', 'https://product.example/objects/1'));
    const link = screen.getByTestId('row-mark');
    expect(link.getAttribute('href')).toBe('https://product.example/objects/1');
    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('aria-label')).toBe('Open in Product');
    expect(screen.getByTestId('glyph')).toBeTruthy();
  });

  it.each(['no_match', 'not_connected'] as const)('draws nothing when %s, even with reserveSlot', (state) => {
    renderMark(answerOf(state), true);
    expect(screen.queryByTestId('row-mark-slot')).toBeNull();
    expect(screen.queryByTestId('row-mark')).toBeNull();
  });

  it.each(['loading', 'unavailable'] as const)('keeps only an empty slot when %s with reserveSlot', (state) => {
    renderMark(answerOf(state), true);
    expect(screen.getByTestId('row-mark-slot').childElementCount).toBe(0);
    expect(screen.queryByTestId('row-mark')).toBeNull();
  });

  it('wraps the found mark in the slot with reserveSlot', () => {
    renderMark(answerOf('match', 'https://product.example/objects/1'), true);
    expect(screen.getByTestId('row-mark-slot').querySelector('[data-testid="row-mark"]')).toBeTruthy();
  });
});
