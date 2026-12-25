import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { toBlob } from 'html-to-image';
import { type ReactNode, useEffect, useState } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CustomDashboardContext, type CustomDashboardContextType } from '../../../../../admin/components/workspaces/custom_dashboards/CustomDashboardContext';
import CustomDashboardReactLayout from '../../../../../admin/components/workspaces/custom_dashboards/CustomDashboardReactLayout';
import { CAPTURE_TIMEOUT_MS } from '../../../../../admin/components/workspaces/custom_dashboards/dashboard-export';
import Chart from '../../../../../components/Chart';
import Loader from '../../../../../components/Loader';
import { MESSAGING$ } from '../../../../../utils/Environment';
import { download } from '../../../../../utils/utils';

const chart = Promise.withResolvers<void>();
const firstMount = vi.fn();
const png = new Blob(['grid'], { type: 'image/png' });

vi.mock('html-to-image', () => ({ toBlob: vi.fn() }));
vi.mock('../../../../../utils/utils', () => ({ download: vi.fn() }));
vi.mock('../../../../../utils/Environment', () => ({ MESSAGING$: { notifyError: vi.fn() } }));
vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));
vi.mock('../../../../../actions/custom_dashboards/customdashboardwidget-action', () => ({ updateCustomDashboardWidgetLayout: vi.fn() }));
vi.mock('../../../../../admin/components/workspaces/custom_dashboards/CustomDashboardContext', async () => {
  const { createContext } = await import('react');
  return { CustomDashboardContext: createContext(null) };
});
vi.mock('react-grid-layout', () => ({ default: ({ children }: { children: ReactNode }) => <div>{children}</div> }));
vi.mock('@filigran/design-system', () => {
  const Wrapper = ({ children }: { children: ReactNode }) => <div>{children}</div>;
  return {
    Paper: Wrapper,
    Menu: Wrapper,
    MenuContent: Wrapper,
    MenuTrigger: Wrapper,
    Button: 'button',
    MenuItem: ({ children, onSelect }: {
      children: ReactNode;
      onSelect: () => void;
    }) => <button type="button" onClick={onSelect}>{children}</button>,
  };
});
vi.mock('react-apexcharts', async () => {
  await chart.promise;
  const label = 'Final chart';
  return { default: () => <div>{label}</div> };
});

let finishLoading: () => void;
vi.mock('../../../../../admin/components/workspaces/custom_dashboards/widgets/WidgetWrapper', () => ({
  default: function Widget({ widget }: { widget: { widget_id: string } }) {
    const [loading, setLoading] = useState(true);
    useEffect(() => {
      if (widget.widget_id === 'first') firstMount();
      else finishLoading = () => setLoading(false);
    }, [widget]);
    const label = 'Visible metric';
    if (widget.widget_id === 'first') return <div>{label}</div>;
    return loading ? <Loader /> : <Chart series={[]} />;
  },
}));

type DashboardFilter = {
  key: string;
  values: string[];
};

type DashboardSpec = {
  parameters?: Record<string, {
    value: string;
    hidden?: boolean;
  }>;
  definitions?: {
    id: string;
    type: 'simulation' | 'scenario' | 'timeRange' | 'startDate' | 'endDate';
  }[];
  timeRanges?: Record<string, string>;
  seriesFilters?: Record<string, DashboardFilter[]>;
  perspectiveFilters?: Record<string, DashboardFilter[]>;
  starts?: Record<string, string>;
  ends?: Record<string, string>;
};

let filterSerial = 0;

const filterGroup = (filters: DashboardFilter[]) => ({
  mode: 'and' as const,
  filters: filters.map(filter => ({
    id: `filter-${filterSerial += 1}`,
    key: filter.key,
    mode: 'or' as const,
    operator: 'eq' as const,
    values: filter.values,
  })),
});

const dashboard = (ids: string[], id = 'one', spec: DashboardSpec = {}) => {
  const context = {
    contextId: 'simulation',
    canChooseDashboard: false,
    setGridReady: vi.fn(),
    customDashboardParameters: spec.parameters ?? {},
    setCustomDashboardParameters: vi.fn(),
    customDashboard: {
      custom_dashboard_id: id,
      custom_dashboard_name: 'Simulation',
      custom_dashboard_parameters: (spec.definitions ?? []).map(definition => ({
        custom_dashboards_parameter_id: definition.id,
        custom_dashboards_parameter_name: definition.id,
        custom_dashboards_parameter_type: definition.type,
      })),
      custom_dashboard_widgets: ids.map(widgetId => ({
        widget_id: widgetId,
        widget_config: {
          time_range: spec.timeRanges?.[widgetId],
          start: spec.starts?.[widgetId],
          end: spec.ends?.[widgetId],
          series: (spec.seriesFilters?.[widgetId] ?? []).map(filter => ({
            name: filter.key,
            filter: filterGroup([filter]),
          })),
          perspective: spec.perspectiveFilters?.[widgetId]
            ? {
                name: 'perspective',
                filter: filterGroup(spec.perspectiveFilters[widgetId]),
              }
            : undefined,
        },
      })),
    },
  } as unknown as CustomDashboardContextType;
  return (
    <CustomDashboardContext.Provider value={context}>
      <CustomDashboardReactLayout readOnly />
    </CustomDashboardContext.Provider>
  );
};

const advance = async (ms: number) => act(async () => {
  await vi.advanceTimersByTimeAsync(ms);
});
const startExport = () => fireEvent.click(screen.getByText('Export as PNG'));
const disabled = () => (screen.getByText('Export') as HTMLButtonElement).disabled;

describe('read-only dashboard export', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(800);
    vi.mocked(toBlob).mockResolvedValue(png);
    let first = true;
    vi.stubGlobal('IntersectionObserver', class {
      constructor(private callback: IntersectionObserverCallback) {}

      observe(target: Element) {
        this.callback([{
          target,
          isIntersecting: first,
        } as IntersectionObserverEntry], this as unknown as IntersectionObserver);
        first = false;
      }

      disconnect() {}
    });
  });
  afterEach(() => {
    cleanup();
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    vi.clearAllMocks();
  });

  it('waits for the offscreen loader and nested chart without remounting the first widget', async () => {
    const { container } = render(dashboard(['first', 'last']));
    await advance(200);
    const grid = container.querySelector('.dashboard-container')!;
    expect(grid.querySelector('[aria-busy]')).toBeNull();
    expect(disabled()).toBe(false);
    startExport();
    expect(disabled()).toBe(true);
    expect(grid.querySelector('div[aria-busy="true"]')).toBeTruthy();
    await advance(2000);
    expect(toBlob).not.toHaveBeenCalled();
    act(() => finishLoading());
    expect(grid.querySelector('span[hidden][aria-busy="true"]')).toBeTruthy();
    await advance(2000);
    expect(toBlob).not.toHaveBeenCalled();
    vi.mocked(toBlob).mockImplementationOnce(async (node) => {
      expect(node).toBe(grid);
      expect(node.textContent).toContain('Visible metric');
      expect(node.textContent).toContain('Final chart');
      expect(node.textContent).not.toContain('Export');
      return png;
    });
    await act(async () => {
      chart.resolve();
      await vi.dynamicImportSettled();
    });
    await advance(2200);
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(download).toHaveBeenCalledTimes(1);
    expect(firstMount).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('Final chart')).toBeNull();
    expect(disabled()).toBe(false);
  });

  it('disables export on an empty grid', async () => {
    render(dashboard([]));
    await advance(200);
    expect(disabled()).toBe(true);
  });

  it('times out a stuck loader and restores lazy rendering', async () => {
    const { container } = render(dashboard(['first', 'last']));
    await advance(200);
    startExport();
    await advance(30100);
    expect(MESSAGING$.notifyError).toHaveBeenCalledTimes(1);
    expect(container.querySelector('[aria-busy]')).toBeNull();
    expect(toBlob).not.toHaveBeenCalled();
    expect(disabled()).toBe(false);
  });

  it('reports a failed capture and permits a successful retry', async () => {
    vi.mocked(toBlob).mockRejectedValueOnce(new Error('capture failed'));
    render(dashboard(['first']));
    await advance(200);
    startExport();
    await advance(2000);
    expect(MESSAGING$.notifyError).toHaveBeenCalledTimes(1);
    expect(download).not.toHaveBeenCalled();
    expect(disabled()).toBe(false);
    startExport();
    await advance(2000);
    expect(download).toHaveBeenCalledTimes(1);
  });

  it('discards an in-flight capture when the dashboard changes', async () => {
    const capture = Promise.withResolvers<Blob>();
    vi.mocked(toBlob).mockReturnValueOnce(capture.promise);
    const { rerender } = render(dashboard(['first']));
    await advance(200);
    startExport();
    await advance(2000);
    expect(toBlob).toHaveBeenCalledTimes(1);
    rerender(dashboard(['first'], 'two'));
    capture.resolve(png);
    await advance(200);
    expect(download).not.toHaveBeenCalled();
    expect(MESSAGING$.notifyError).not.toHaveBeenCalled();
    expect(disabled()).toBe(false);
  });

  it('times out a stalled capture, restores lazy rendering and permits a successful retry', async () => {
    // Arrange
    const stalled = Promise.withResolvers<Blob | null>();
    vi.mocked(toBlob).mockReturnValueOnce(stalled.promise);
    const { container } = render(dashboard(['first', 'last']));
    await advance(200);
    const grid = container.querySelector('.dashboard-container')!;

    // Act: start export and finish loading widgets so toBlob is reached and stalls
    startExport();
    act(() => finishLoading());
    await act(async () => {
      chart.resolve();
      await vi.dynamicImportSettled();
    });
    await advance(2200);

    // Assert: capture is in flight with temporary namespace and Export disabled
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(grid.getAttribute('xmlns:data')).toBe('ApexChartsNS');
    expect(screen.getByText('Final chart')).toBeTruthy();
    expect(disabled()).toBe(true);

    // Act: exceed capture timeout
    await advance(CAPTURE_TIMEOUT_MS);

    // Assert: error reported, namespace removed, lazy rendering restored, Export re-enabled
    expect(MESSAGING$.notifyError).toHaveBeenCalledTimes(1);
    expect(download).not.toHaveBeenCalled();
    expect(grid.hasAttribute('xmlns:data')).toBe(false);
    expect(screen.queryByText('Final chart')).toBeNull();
    expect(disabled()).toBe(false);

    // Act: retry export
    startExport();
    act(() => finishLoading());
    await advance(2200);

    // Assert: retry succeeds and UI resets
    expect(download).toHaveBeenCalledTimes(1);
    expect(screen.queryByText('Final chart')).toBeNull();
    expect(disabled()).toBe(false);
  });

  const home = (timeRange: string) => dashboard(['first'], 'home', {
    parameters: {
      refresh: {
        value: '0',
        hidden: true,
      },
    },
    timeRanges: { first: timeRange },
  });

  const reachCapture = async () => {
    await advance(200);
    startExport();
    await advance(2000);
  };

  it('aborts before capture when the home time range changes and does not restart', async () => {
    // Arrange
    const { rerender } = render(home('LAST_QUARTER'));
    await advance(200);

    // Act: export starts against the current range, then the home range changes
    startExport();
    expect(disabled()).toBe(true);
    rerender(home('LAST_DAY'));
    await advance(CAPTURE_TIMEOUT_MS);

    // Assert: the in-flight wait was aborted and no new capture started
    expect(toBlob).not.toHaveBeenCalled();
    expect(download).not.toHaveBeenCalled();
    expect(MESSAGING$.notifyError).not.toHaveBeenCalled();
    expect(disabled()).toBe(false);
  });

  it('aborts during toBlob when applied filters change and does not download or restart', async () => {
    // Arrange: list filters are the applied query; parameters and time range stay put
    const stalled = Promise.withResolvers<Blob | null>();
    vi.mocked(toBlob).mockReturnValueOnce(stalled.promise);
    const spec = (values: string[]): DashboardSpec => ({
      parameters: { sim: { value: 'exercise-1' } },
      timeRanges: { first: 'LAST_QUARTER' },
      perspectiveFilters: {
        first: [{
          key: 'base_entity',
          values,
        }],
      },
    });
    const { rerender } = render(dashboard(['first'], 'one', spec(['finding'])));
    await reachCapture();
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(disabled()).toBe(true);

    // Act: the list filter changes while html-to-image is still capturing
    rerender(dashboard(['first'], 'one', spec(['simulation'])));
    stalled.resolve(png);
    await advance(CAPTURE_TIMEOUT_MS);

    // Assert: abort clears pending and the late blob is not downloaded or retried
    expect(download).not.toHaveBeenCalled();
    expect(MESSAGING$.notifyError).not.toHaveBeenCalled();
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(disabled()).toBe(false);
  });

  it('aborts during toBlob when the effective dashboard time range changes and does not restart', async () => {
    // Arrange: the widget follows the dashboard range, so only that parameter is applied
    const stalled = Promise.withResolvers<Blob | null>();
    vi.mocked(toBlob).mockReturnValueOnce(stalled.promise);
    const spec = (range: string, start: string): DashboardSpec => ({
      definitions: [
        {
          id: 'range',
          type: 'timeRange',
        },
        {
          id: 'start',
          type: 'startDate',
        },
      ],
      parameters: {
        range: { value: range },
        start: { value: start },
      },
      timeRanges: { first: 'DEFAULT' },
    });
    const { rerender } = render(dashboard(['first'], 'one', spec('CUSTOM', '2024-01-01T00:00:00.000Z')));
    await reachCapture();
    expect(toBlob).toHaveBeenCalledTimes(1);

    // Act: the custom start that DEFAULT resolves to changes during capture
    rerender(dashboard(['first'], 'one', spec('CUSTOM', '2024-02-01T00:00:00.000Z')));
    stalled.resolve(png);
    await advance(200);

    // Assert
    expect(download).not.toHaveBeenCalled();
    expect(MESSAGING$.notifyError).not.toHaveBeenCalled();
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(disabled()).toBe(false);
  });

  it('does not cancel an export when applied filters rerender with the same values', async () => {
    // Arrange: new objects and filter ids, same applied values and home time range
    const stalled = Promise.withResolvers<Blob | null>();
    vi.mocked(toBlob).mockReturnValueOnce(stalled.promise);
    const spec = (hidden: boolean): DashboardSpec => ({
      parameters: {
        sim: {
          value: 'exercise-1',
          hidden,
        },
        refresh: {
          value: '0',
          hidden: true,
        },
      },
      timeRanges: { first: 'LAST_QUARTER' },
      seriesFilters: {
        first: [{
          key: 'base_simulation_side',
          values: ['sim'],
        }],
      },
    });
    const { rerender } = render(dashboard(['first'], 'home', spec(false)));
    await reachCapture();
    expect(toBlob).toHaveBeenCalledTimes(1);

    // Act: equivalent rerender while toBlob is in flight, then the same capture resolves
    rerender(dashboard(['first'], 'home', spec(true)));
    await advance(200);
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(disabled()).toBe(true);
    stalled.resolve(png);
    await advance(200);

    // Assert: the original capture downloads once
    expect(download).toHaveBeenCalledTimes(1);
    expect(MESSAGING$.notifyError).not.toHaveBeenCalled();
    expect(disabled()).toBe(false);
  });
});
