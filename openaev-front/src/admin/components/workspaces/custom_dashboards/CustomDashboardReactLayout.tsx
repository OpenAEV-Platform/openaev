import { Button, Menu, MenuContent, MenuItem, MenuTrigger, Paper } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import { type CSSProperties, type FunctionComponent, memo, type ReactNode, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import ReactGridLayout, { type Layout, type LayoutItem } from 'react-grid-layout';

import { updateCustomDashboardWidgetLayout } from '../../../../actions/custom_dashboards/customdashboardwidget-action';
import { useFormatter } from '../../../../components/i18n';
import { type CustomDashboard, type CustomDashboardParameters, type FilterGroup, type Widget, type WidgetLayout } from '../../../../utils/api-types';
import { MESSAGING$ } from '../../../../utils/Environment';
import { CustomDashboardContext, type ParameterOption } from './CustomDashboardContext';
import { type DashboardFormat, exportDashboard } from './dashboard-export';
import { LAST_QUARTER_TIME_RANGE } from './widgets/configuration/common/TimeRangeUtils';
import WidgetWrapper from './widgets/WidgetWrapper';

interface LazyWidgetProps {
  children: ReactNode;
  exporting: boolean;
}

const LazyWidget = memo(function LazyWidget({ children, exporting }: LazyWidgetProps) {
  const ref = useRef<HTMLDivElement>(null);
  const [isVisible, setIsVisible] = useState(
    typeof IntersectionObserver === 'undefined',
  );

  useEffect(() => {
    const el = ref.current;
    if (!el || isVisible) return undefined;
    const observer = new IntersectionObserver(
      ([entry]) => {
        if (entry.isIntersecting) {
          setIsVisible(true);
          observer.disconnect();
        }
      },
      { rootMargin: '200px' },
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, [isVisible]);

  const mounted = isVisible || exporting;
  return (
    <div ref={ref} data-widget-mounted={mounted || undefined} style={{ height: '100%' }}>
      {mounted ? children : null}
    </div>
  );
});

const APPLIED_TIME_RANGES = new Set([
  'ALL_TIME',
  'CUSTOM',
  'LAST_DAY',
  'LAST_WEEK',
  'LAST_MONTH',
  'LAST_QUARTER',
  'LAST_SEMESTER',
  'LAST_YEAR',
]);

type WidgetQueryConfig = {
  time_range?: string;
  start?: string | null;
  end?: string | null;
  series?: { filter?: FilterGroup }[];
  perspective?: { filter?: FilterGroup };
};

const byText = (left: string, right: string) => {
  if (left < right) return -1;
  if (left > right) return 1;
  return 0;
};

const namedTimeRange = (value: string | undefined) => (
  value && APPLIED_TIME_RANGES.has(value) ? value : LAST_QUARTER_TIME_RANGE
);

// Engine queries substitute a parameter id stored in a filter or a custom bound
// (`parameters.getOrDefault(value, value)`). An unknown id stays a literal value.
const resolveAppliedValue = (value: string, parameters: Record<string, ParameterOption>) => {
  if (Object.hasOwn(parameters, value)) return parameters[value]?.value ?? '';
  return value;
};

const appliedFilterGroup = (group: FilterGroup | undefined, parameters: Record<string, ParameterOption>) => [
  group?.mode ?? '',
  (group?.filters ?? []).map(filter => [
    filter.key,
    filter.operator ?? '',
    filter.mode ?? '',
    (filter.values ?? []).map(value => resolveAppliedValue(value, parameters)),
  ]),
];

const widgetQueryConfig = (widget: Widget): WidgetQueryConfig => (
  (widget.widget_config as WidgetQueryConfig | undefined) ?? {}
);

// Values the widgets are actually querying. Filter ids are left out: rebuilding
// the same filters (the home dashboard does this on an equivalent render) must
// not look like a new query. The home time range lives on each widget.
const appliedDashboardFilters = (
  dashboard: CustomDashboard | undefined,
  parameters: Record<string, ParameterOption> | undefined,
) => {
  const applied = parameters ?? {};
  const definitions = dashboard?.custom_dashboard_parameters ?? [];
  const parameterId = (type: CustomDashboardParameters['custom_dashboards_parameter_type']) => (
    definitions.find(parameter => parameter.custom_dashboards_parameter_type === type)?.custom_dashboards_parameter_id
  );
  const timeRangeId = parameterId('timeRange');
  const startId = parameterId('startDate');
  const endId = parameterId('endDate');
  const dashboardRange = timeRangeId ? applied[timeRangeId]?.value : undefined;
  const dashboardStart = startId ? (applied[startId]?.value ?? '') : '';
  const dashboardEnd = endId ? (applied[endId]?.value ?? '') : '';
  const parameterValues = Object.keys(applied)
    .sort(byText)
    .map(key => [key, applied[key]?.value ?? '']);
  const widgets = [...(dashboard?.custom_dashboard_widgets ?? [])]
    .sort((left, right) => byText(left.widget_id, right.widget_id))
    .map((widget) => {
      const config = widgetQueryConfig(widget);
      const widgetRange = config.time_range;
      let timeRange = '';
      if (widgetRange && widgetRange !== 'DEFAULT') timeRange = namedTimeRange(widgetRange);
      else if (widgetRange === 'DEFAULT') timeRange = namedTimeRange(dashboardRange);
      const customWidget = widgetRange === 'CUSTOM';
      const customDashboardRange = (!widgetRange || widgetRange === 'DEFAULT') && dashboardRange === 'CUSTOM';
      let start = '';
      let end = '';
      if (customWidget) {
        start = config.start ? resolveAppliedValue(config.start, applied) : '';
        end = config.end ? resolveAppliedValue(config.end, applied) : '';
      } else if (customDashboardRange) {
        start = dashboardStart;
        end = dashboardEnd;
      }
      return [
        widget.widget_id,
        timeRange,
        start,
        end,
        (config.series ?? []).map(series => appliedFilterGroup(series.filter, applied)),
        appliedFilterGroup(config.perspective?.filter, applied),
      ];
    });
  return JSON.stringify([parameterValues, widgets]);
};

type PendingExport = {
  dashboardId: string;
  format: DashboardFormat;
  filters: string;
};

const CustomDashboardReactLayout: FunctionComponent<{
  readOnly: boolean;
  style?: CSSProperties;
}> = ({ readOnly, style = {} }) => {
  const { customDashboard, customDashboardParameters, setCustomDashboard, setGridReady } = useContext(CustomDashboardContext);

  const { t } = useFormatter();
  const theme = useTheme();
  const gridRef = useRef<HTMLDivElement>(null);
  const [pending, setPending] = useState<PendingExport | null>(null);
  const dashboardId = customDashboard?.custom_dashboard_id;
  const exporting = pending !== null && pending.dashboardId === dashboardId;

  // Track container width for responsive grid
  const [containerWidth, setContainerWidth] = useState(0);

  // Hide grid until container has been measured (prevents initial layout animation)
  const [isReady, setIsReady] = useState(false);
  useEffect(() => {
    const timeout = setTimeout(() => {
      setIsReady(true);
      setGridReady(true); // Notify parent that grid is ready
    }, 150);
    return () => clearTimeout(timeout);
  }, [setGridReady]);

  // Measure container width on mount and resize
  useEffect(() => {
    const container = gridRef.current;
    if (!container) return undefined;

    const updateWidth = () => {
      setContainerWidth(container.clientWidth);
    };

    const resizeObserver = new ResizeObserver(updateWidth);
    resizeObserver.observe(container);
    updateWidth(); // Initial measurement

    return () => {
      resizeObserver.disconnect();
    };
  }, []);

  const [deleting, setDeleting] = useState(false);
  const [idToResize, setIdToResize] = useState<string | null>(null);
  const handleResize = (updatedWidget: string | null) => setIdToResize(updatedWidget);

  const [fullscreenWidgets, setFullscreenWidgets] = useState<Record<string, boolean>>({});

  // Map of widget layouts, refreshed when dashboard is updated (like OpenCTI).
  // We use a local map of layouts to avoid a lot of computation when only changing position
  // or dimension of widgets.
  const [widgetsLayouts, setWidgetsLayouts] = useState<Record<string, LayoutItem>>({});

  const widgetsArray = useMemo(
    () => customDashboard?.custom_dashboard_widgets ?? [],
    [customDashboard?.custom_dashboard_widgets],
  );

  const retryMessage = t('Something went wrong. Please refresh the page or try again later.');
  const dashboardName = customDashboard?.custom_dashboard_name;
  const background = theme.palette.background.default;
  // Taken when export starts. A later change of these values (including while
  // toBlob is in flight) aborts that signal and clears pending. The effect must
  // not start a second capture; an equivalent rerender keeps this string.
  const appliedFilters = useMemo(
    () => appliedDashboardFilters(customDashboard, customDashboardParameters),
    [customDashboard, customDashboardParameters],
  );
  useLayoutEffect(() => {
    if (!pending) return undefined;
    const grid = gridRef.current;
    const filtersChanged = pending.filters !== appliedFilters;
    if (!grid || !exporting || !dashboardName || !widgetsArray.length || filtersChanged) {
      setPending(null);
      return undefined;
    }
    const controller = new AbortController();
    const { signal } = controller;
    exportDashboard(grid, widgetsArray.length, dashboardName, pending.format, background, signal)
      .catch(() => {
        if (!signal.aborted) MESSAGING$.notifyError(retryMessage);
      })
      .finally(() => {
        if (!signal.aborted) setPending(null);
      });
    return () => controller.abort();
  }, [pending, exporting, dashboardName, widgetsArray.length, background, retryMessage, appliedFilters]);

  const disabled = !isReady || !containerWidth || !widgetsArray.length || !!pending || !dashboardId;
  const startExport = (format: DashboardFormat) => {
    if (!disabled && dashboardId) {
      setPending({
        dashboardId,
        format,
        filters: appliedFilters,
      });
    }
  };

  useEffect(() => {
    setWidgetsLayouts(
      widgetsArray.reduce<Record<string, LayoutItem>>((res, widget) => {
        if (widget.widget_layout) {
          res[widget.widget_id] = {
            i: widget.widget_id,
            x: widget.widget_layout.widget_layout_x,
            y: widget.widget_layout.widget_layout_y,
            w: widget.widget_layout.widget_layout_w,
            h: widget.widget_layout.widget_layout_h,
          };
        }
        return res;
      }, {}),
    );
  }, [widgetsArray]);

  useEffect(() => {
    const timeout = setTimeout(() => {
      window.dispatchEvent(new Event('resize'));
    }, 1200);
    return () => {
      clearTimeout(timeout);
    };
  }, []);

  const handleWidgetUpdate = useCallback((widget: Widget) => {
    setCustomDashboard((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        custom_dashboard_widgets: (prev.custom_dashboard_widgets ?? []).map(w =>
          w.widget_id === widget.widget_id ? widget : w,
        ),
      };
    });
  }, [setCustomDashboard]);

  const handleWidgetDelete = useCallback((widgetId: string) => {
    setDeleting(true);
    setCustomDashboard((prev) => {
      if (!prev) return prev;
      return {
        ...prev,
        custom_dashboard_widgets: (prev.custom_dashboard_widgets ?? []).filter(w => w.widget_id !== widgetId),
      };
    });
  }, [setCustomDashboard]);

  const onSetFullscreen = useCallback((widgetId: string, fullscreen: boolean) => {
    setFullscreenWidgets(prev => ({
      ...prev,
      [widgetId]: fullscreen,
    }));
  }, []);

  const onLayoutChange = (layouts: Layout) => {
    if (deleting || !customDashboard) {
      setDeleting(false);
      return;
    }

    // Build maps for quick lookup
    const newLayouts: Record<string, LayoutItem> = {};
    const layoutMap = new Map<string, WidgetLayout>();
    layouts.forEach((layout) => {
      newLayouts[layout.i] = layout;
      layoutMap.set(layout.i, {
        widget_layout_h: layout.h,
        widget_layout_w: layout.w,
        widget_layout_x: layout.x,
        widget_layout_y: layout.y,
      });
    });

    // Update local layouts state immediately (same pattern as OpenCTI)
    setWidgetsLayouts(newLayouts);

    // Filter to only layouts that actually changed
    const changedLayouts = layouts.filter((layout) => {
      const widget = customDashboard.custom_dashboard_widgets?.find(w => w.widget_id === layout.i);
      if (!widget?.widget_layout) return true;
      return (
        widget.widget_layout.widget_layout_x !== layout.x
        || widget.widget_layout.widget_layout_y !== layout.y
        || widget.widget_layout.widget_layout_w !== layout.w
        || widget.widget_layout.widget_layout_h !== layout.h
      );
    });

    // Only make API calls for changed layouts (don't update React state to avoid re-renders)
    if (changedLayouts.length > 0) {
      Promise.all(
        changedLayouts.map(layout =>
          updateCustomDashboardWidgetLayout(customDashboard.custom_dashboard_id, layout.i, layoutMap.get(layout.i)!),
        ),
      );
    }
  };

  const paperStyle = {
    height: '100%',
    margin: 0,
    overflow: 'hidden',
    transition: 'box-shadow 0.3s, border-color 0.3s',
  };

  // Compute layouts directly for data-grid prop to avoid timing issues
  const getWidgetLayout = (widget: Widget): LayoutItem => {
    // First check local state (for user-modified positions)
    if (widgetsLayouts[widget.widget_id]) {
      return widgetsLayouts[widget.widget_id];
    }
    // Fall back to widget data
    if (widget.widget_layout) {
      return {
        i: widget.widget_id,
        x: widget.widget_layout.widget_layout_x,
        y: widget.widget_layout.widget_layout_y,
        w: widget.widget_layout.widget_layout_w,
        h: widget.widget_layout.widget_layout_h,
      };
    }
    // Default layout
    return {
      i: widget.widget_id,
      x: 0,
      y: 0,
      w: 4,
      h: 2,
    };
  };

  return (
    <div
      style={{
        ...style,
        width: '100%',
        visibility: isReady ? 'visible' : 'hidden',
      }}
    >
      <div style={{
        display: 'flex',
        justifyContent: 'flex-end',
        marginBottom: theme.spacing(1.5),
      }}
      >
        <Menu>
          <MenuTrigger asChild>
            <Button priority="secondary" disabled={disabled}>{t('Export')}</Button>
          </MenuTrigger>
          <MenuContent align="end">
            <MenuItem onSelect={() => startExport('png')}>{t('Export as PNG')}</MenuItem>
            <MenuItem onSelect={() => startExport('pdf')}>{t('Export to PDF')}</MenuItem>
          </MenuContent>
        </Menu>
      </div>
      <div ref={gridRef} className="dashboard-container">
        <ReactGridLayout
          className="layout"
          width={containerWidth || 1200}
          gridConfig={{
            margin: [20, 20],
            containerPadding: [0, 0],
            rowHeight: 50,
            cols: 12,
          }}
          dragConfig={{
            cancel: '.noDrag,.MuiAutocomplete-paper,.MuiModal-backdrop,.MuiPopover-paper,.MuiDialog-paper',
            enabled: !readOnly,
          }}
          resizeConfig={{ enabled: !readOnly }}
          onLayoutChange={!readOnly ? onLayoutChange : undefined}
          onResizeStart={!readOnly ? (_layout, _oldItem, newItem) => handleResize(newItem?.i ?? null) : undefined}
          onResizeStop={!readOnly ? () => handleResize(null) : undefined}
        >
          {widgetsArray.map((widget) => {
            const layout = getWidgetLayout(widget);
            return (
              <Paper
                key={widget.widget_id}
                data-grid={layout}
                padding={0}
                style={paperStyle}
              >
                <LazyWidget exporting={exporting}>
                  <WidgetWrapper
                    widget={widget}
                    fullscreen={fullscreenWidgets[widget.widget_id] ?? false}
                    setFullscreen={onSetFullscreen}
                    handleWidgetUpdate={handleWidgetUpdate}
                    handleWidgetDelete={handleWidgetDelete}
                    readOnly={readOnly}
                    idToResize={idToResize}
                  />
                </LazyWidget>
              </Paper>
            );
          })}
        </ReactGridLayout>
      </div>
    </div>
  );
};

export default CustomDashboardReactLayout;
