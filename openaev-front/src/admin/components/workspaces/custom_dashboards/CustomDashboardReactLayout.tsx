import { Button, Menu, MenuContent, MenuItem, MenuTrigger, Paper } from '@filigran/design-system';
import { useTheme } from '@mui/material/styles';
import { type CSSProperties, type FunctionComponent, memo, type ReactNode, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import ReactGridLayout, { type Layout, type LayoutItem } from 'react-grid-layout';

import { updateCustomDashboardWidgetLayout } from '../../../../actions/custom_dashboards/customdashboardwidget-action';
import { useFormatter } from '../../../../components/i18n';
import { type Widget, type WidgetLayout } from '../../../../utils/api-types';
import { MESSAGING$ } from '../../../../utils/Environment';
import { CustomDashboardContext } from './CustomDashboardContext';
import { type DashboardFormat, exportDashboard } from './dashboard-export';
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

const CustomDashboardReactLayout: FunctionComponent<{
  readOnly: boolean;
  style?: CSSProperties;
}> = ({ readOnly, style = {} }) => {
  const { customDashboard, setCustomDashboard, setGridReady } = useContext(CustomDashboardContext);

  const { t } = useFormatter();
  const theme = useTheme();
  const gridRef = useRef<HTMLDivElement>(null);
  const [pending, setPending] = useState<{ dashboardId: string; format: DashboardFormat } | null>(null);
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
  useLayoutEffect(() => {
    if (!pending) return undefined;
    const grid = gridRef.current;
    if (!grid || !exporting || !dashboardName || !widgetsArray.length) {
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
  }, [pending, exporting, dashboardName, widgetsArray.length, background, retryMessage]);

  const disabled = !isReady || !containerWidth || !widgetsArray.length || !!pending || !dashboardId;
  const startExport = (format: DashboardFormat) => {
    if (!disabled && dashboardId) setPending({ dashboardId, format });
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
      <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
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
