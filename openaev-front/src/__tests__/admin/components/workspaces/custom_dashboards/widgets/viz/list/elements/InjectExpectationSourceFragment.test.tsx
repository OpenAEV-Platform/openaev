import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import InjectExpectationSourceFragment from '../../../../../../../../../admin/components/workspaces/custom_dashboards/widgets/viz/list/elements/InjectExpectationSourceFragment';
import { type EsBase } from '../../../../../../../../../utils/api-types';

const searchAssetsByIdAsOption = vi.fn();

vi.mock('../../../../../../../../../actions/assets/endpoint-actions', () => ({ searchAssetsByIdAsOption: (...args: unknown[]) => searchAssetsByIdAsOption(...args) }));
vi.mock('../../../../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

const theme = createTheme();

type PendingSearch = {
  ids: string[];
  resolve: (value: {
    data: {
      id: string;
      label: string;
    }[];
  }) => void;
  reject: (reason?: unknown) => void;
};

let requests: PendingSearch[] = [];
let sequence = 0;

const nextId = (name: string) => `${name}-${sequence += 1}`;

const asset = (id: string) => ({ base_asset_side: id }) as EsBase;

const sources = (ids: string[]) => (
  <ThemeProvider theme={theme}>
    <TooltipProvider>
      {ids.map((id, index) => <InjectExpectationSourceFragment key={index} element={asset(id)} />)}
    </TooltipProvider>
  </ThemeProvider>
);

const busyNodes = (container: HTMLElement) => Array.from(container.querySelectorAll('[aria-busy="true"]'));

const flushBatch = async () => {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(0);
  });
};

describe('InjectExpectationSourceFragment', () => {
  beforeEach(() => {
    requests = [];
    searchAssetsByIdAsOption.mockImplementation((ids: string[]) => new Promise((resolve, reject) => {
      requests.push({
        ids: [...ids],
        resolve,
        reject,
      });
    }));
    vi.useFakeTimers();
  });
  afterEach(() => {
    cleanup();
    vi.clearAllTimers();
    vi.useRealTimers();
    vi.clearAllMocks();
  });

  it('stays busy on a real node until a batched lookup succeeds or misses, then reuses the cache', async () => {
    const found = nextId('found');
    const missing = nextId('missing');
    const { container, rerender } = render(sources([found, missing]));

    expect(busyNodes(container)).toHaveLength(2);
    expect(busyNodes(container).every(node => node instanceof HTMLElement && node.isConnected)).toBe(true);
    expect(screen.getAllByText('endpoint')).toHaveLength(2);
    expect(searchAssetsByIdAsOption).not.toHaveBeenCalled();

    await flushBatch();
    expect(searchAssetsByIdAsOption).toHaveBeenCalledTimes(1);
    expect(searchAssetsByIdAsOption).toHaveBeenCalledWith([found, missing]);
    expect(busyNodes(container)).toHaveLength(2);

    await act(async () => {
      requests[0].resolve({
        data: [{
          id: found,
          label: 'Workstation',
        }],
      });
    });
    expect(container.querySelector('[aria-busy]')).toBeNull();
    expect(screen.getByText('Workstation')).toBeTruthy();
    expect(screen.getByText('endpoint')).toBeTruthy();

    rerender(sources([found, missing]));
    expect(container.querySelector('[aria-busy]')).toBeNull();
    expect(searchAssetsByIdAsOption).toHaveBeenCalledTimes(1);
    expect(screen.getByText('Workstation')).toBeTruthy();
    expect(screen.getByText('endpoint')).toBeTruthy();
  });

  it('stays busy when the target changes until the new lookup errors, and keeps the cached miss', async () => {
    const first = nextId('first');
    const second = nextId('second');
    const { container, rerender } = render(sources([first]));
    expect(busyNodes(container)).toHaveLength(1);

    await flushBatch();
    rerender(sources([second]));
    expect(busyNodes(container)).toHaveLength(1);
    expect(screen.getByText('endpoint')).toBeTruthy();
    expect(screen.queryByText('Ignored')).toBeNull();

    await act(async () => {
      requests[0].resolve({
        data: [{
          id: first,
          label: 'Ignored',
        }],
      });
    });
    expect(busyNodes(container)).toHaveLength(1);
    expect(screen.queryByText('Ignored')).toBeNull();

    await flushBatch();
    expect(searchAssetsByIdAsOption).toHaveBeenCalledTimes(2);
    await act(async () => {
      requests[1].reject(new Error('restricted'));
    });
    expect(container.querySelector('[aria-busy]')).toBeNull();
    expect(screen.getByText('endpoint')).toBeTruthy();

    rerender(sources([second]));
    expect(container.querySelector('[aria-busy]')).toBeNull();
    expect(searchAssetsByIdAsOption).toHaveBeenCalledTimes(2);

    rerender(sources([first]));
    expect(container.querySelector('[aria-busy]')).toBeNull();
    expect(screen.getByText('Ignored')).toBeTruthy();
    expect(searchAssetsByIdAsOption).toHaveBeenCalledTimes(2);
  });
});
