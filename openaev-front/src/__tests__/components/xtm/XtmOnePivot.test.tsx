import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen, within } from '@testing-library/react';
import { type ReactElement } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { EMBLEM_FOUND_XTM_ONE, EMBLEM_MUTED } from '../../../components/xtm/XtmEmblem';
import XtmOnePivot, { XTM_ONE_PRODUCT, XtmOneMatchPreview, XtmOnePivotView, XtmOneRowMark } from '../../../components/xtm/XtmOnePivot';

const can = vi.fn();
const mockUseCounterpart = vi.fn();
vi.mock('../../../components/xtm/useCounterpart', () => ({ default: (...args: unknown[]) => mockUseCounterpart(...args) }));
vi.mock('../../../components/i18n', () => ({
  useFormatter: () => ({
    t: (s: string) => s,
    n: (v: number) => `${v}`,
    fsd: (d: string) => d.slice(0, 10),
  }),
}));
vi.mock('../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can }) }));
vi.mock('../../../actions/xtm/counterpart-actions', () => ({
  fetchXtmConnections: vi.fn(),
  lookupCounterparts: vi.fn(),
}));

const renderView = (element: ReactElement) => render(
  <ThemeProvider theme={createTheme()}><TooltipProvider>{element}</TooltipProvider></ThemeProvider>,
);

const MATCH = {
  state: 'match' as const,
  product: 'xtmone',
  counterpart: {
    counterpart_url: 'https://xtm-one.example/ctem/inventory/assets/7f1c',
    counterpart_name: 'web-02',
    counterpart_entity_type: 'asset',
    counterpart_facts: [
      {
        fact_key: 'criticality',
        fact_value: 'high',
      },
      {
        fact_key: 'category',
        fact_value: 'server',
      },
    ],
  },
};

describe('XtmOnePivotView (contract v3: icon-only emblem, canonical XTM One purple)', () => {
  beforeEach(() => {
    can.mockReturnValue(true);
  });
  afterEach(cleanup);

  it('given a match should be an icon-only link to the inventory asset, named, with no text', () => {
    renderView(<XtmOnePivotView answer={MATCH} />);
    const link = screen.getByTestId('xtm-one-pivot-found');
    expect(link.getAttribute('href')).toBe('https://xtm-one.example/ctem/inventory/assets/7f1c');
    expect(link.getAttribute('aria-label')).toBe('Open in XTM One');
    expect(link.textContent).toBe('');
  });

  it('given a match should paint the glyph in the canonical XTM One purple, at the md emblem size', () => {
    renderView(<XtmOnePivotView answer={MATCH} />);
    const link = screen.getByTestId('xtm-one-pivot-found');
    expect(link.className).toContain('h-9');
    expect(EMBLEM_FOUND_XTM_ONE).toBe('var(--color-filigran-ia-primary)');
    expect(within(link).getByTestId('xtm-emblem-mask')).toBeTruthy();
  });

  it('given connected without a match should show the greyed emblem named "Not found in XTM One"', () => {
    renderView(
      <XtmOnePivotView answer={{
        state: 'no_match',
        product: 'xtmone',
      }}
      />,
    );
    const button = screen.getByTestId('xtm-one-pivot-not-found');
    expect(button.getAttribute('aria-disabled')).toBe('true');
    expect(button.getAttribute('aria-label')).toBe('Not found in XTM One');
    expect(EMBLEM_MUTED).toBe('var(--icon-disabled)');
  });

  it('given not connected and an administrator should link the greyed emblem to the connection guide', () => {
    renderView(
      <XtmOnePivotView answer={{
        state: 'not_connected',
        product: 'xtmone',
      }}
      />,
    );
    const link = screen.getByTestId('xtm-one-pivot-not-connected');
    expect(link.tagName).toBe('A');
    expect(link.getAttribute('aria-label')).toBe('Connect XTM One');
  });

  it('given not connected and no right to configure should show the greyed emblem with no action', () => {
    can.mockReturnValue(false);
    renderView(
      <XtmOnePivotView answer={{
        state: 'not_connected',
        product: 'xtmone',
      }}
      />,
    );
    const button = screen.getByTestId('xtm-one-pivot-not-connected');
    expect(button.tagName).toBe('BUTTON');
    expect(button.getAttribute('aria-label')).toBe('XTM One is not connected');
  });
});

describe('XtmOneMatchPreview', () => {
  afterEach(cleanup);

  it('given a match should show the asset name and the facts XTM One answered, with OpenAEV labels', () => {
    renderView(<XtmOneMatchPreview answer={MATCH} />);
    expect(screen.getByText('web-02')).toBeTruthy();
    expect(screen.getByText('High')).toBeTruthy();
    expect(screen.getByText('Server')).toBeTruthy();
    expect(screen.getByText('Asset')).toBeTruthy();
  });

  it('given XTM One lower-case enums should never render the raw values', () => {
    renderView(
      <XtmOneMatchPreview answer={{
        ...MATCH,
        counterpart: {
          ...MATCH.counterpart,
          counterpart_facts: [
            {
              fact_key: 'criticality',
              fact_value: 'very_high',
            },
            {
              fact_key: 'category',
              fact_value: 'generic_asset',
            },
          ],
        },
      }}
      />,
    );
    expect(screen.getByText('Very high')).toBeTruthy();
    expect(screen.getByText('Generic asset')).toBeTruthy();
    expect(screen.queryByText('very_high')).toBeNull();
    expect(screen.queryByText('generic_asset')).toBeNull();
    expect(screen.queryByText('asset')).toBeNull();
  });
});

describe('XtmOnePivot', () => {
  beforeEach(() => {
    can.mockReturnValue(true);
  });
  afterEach(cleanup);

  it('given an asset should look it up in the XTM One product, with no feature flag', () => {
    mockUseCounterpart.mockReturnValue(MATCH);
    renderView(<XtmOnePivot kind="assets" objectKey="web-02" />);
    expect(mockUseCounterpart).toHaveBeenCalledWith('assets', 'web-02', XTM_ONE_PRODUCT);
    expect(screen.getByTestId('xtm-one-pivot-found')).toBeTruthy();
  });
});

describe('XtmOneRowMark', () => {
  afterEach(cleanup);

  it('given a match should look the asset up in XTM One and link the mark to the inventory asset', () => {
    mockUseCounterpart.mockClear();
    mockUseCounterpart.mockReturnValue(MATCH);
    renderView(<XtmOneRowMark kind="assets" objectKey="web-02" />);
    expect(mockUseCounterpart).toHaveBeenCalledWith('assets', 'web-02', XTM_ONE_PRODUCT);
    const mark = screen.getByTestId('xtm-one-row-mark');
    expect(mark.getAttribute('href')).toBe('https://xtm-one.example/ctem/inventory/assets/7f1c');
    expect(mark.getAttribute('aria-label')).toBe('Open in XTM One');
  });

  it('given connected without a match should render nothing, not even a reserved slot', () => {
    mockUseCounterpart.mockReturnValue({
      state: 'no_match',
      product: 'xtmone',
    });
    const { container } = renderView(<XtmOneRowMark kind="assets" objectKey="web-03" reserveSlot />);
    expect(container.textContent).toBe('');
    expect(screen.queryByTestId('xtm-one-row-mark-slot')).toBeNull();
    expect(screen.queryByTestId('xtm-one-row-mark')).toBeNull();
  });

  it('given not connected should render nothing', () => {
    mockUseCounterpart.mockReturnValue({
      state: 'not_connected',
      product: 'xtmone',
    });
    const { container } = renderView(<XtmOneRowMark kind="assets" objectKey="web-02" reserveSlot />);
    expect(container.textContent).toBe('');
  });

  it('given unavailable should draw no error, only an empty reserved slot', () => {
    mockUseCounterpart.mockReturnValue({
      state: 'unavailable',
      product: 'xtmone',
    });
    renderView(<XtmOneRowMark kind="assets" objectKey="web-02" reserveSlot />);
    expect(screen.getByTestId('xtm-one-row-mark-slot').children.length).toBe(0);
  });

  it('given a source link into the connected XTM One should be found without a lookup match', () => {
    mockUseCounterpart.mockReturnValue({
      state: 'no_match',
      product: 'xtmone',
      connectionUrl: 'https://xtm-one.example',
    });
    renderView(<XtmOneRowMark kind="assets" objectKey="web-04" sourceUrl="https://xtm-one.example/ctem/inventory/assets/9a" />);
    expect(screen.getByTestId('xtm-one-row-mark').getAttribute('href')).toBe('https://xtm-one.example/ctem/inventory/assets/9a');
  });
});
