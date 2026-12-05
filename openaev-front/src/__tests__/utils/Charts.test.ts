import { type Theme } from '@mui/material';
import { render } from '@testing-library/react';
import ApexCharts, { type ApexOptions } from 'apexcharts';
import { createElement } from 'react';
import { IntlProvider } from 'react-intl';
import { afterEach, describe, expect, it, vi } from 'vitest';

import PostureRadarWidget from '../../admin/components/workspaces/custom_dashboards/widgets/viz/PostureRadarWidget';
import { type EsSeries, type StructuralHistogramWidget } from '../../utils/api-types';
import {
  areaChartOptions,
  donutChartOptions,
  horizontalBarsChartOptions,
  lineChartOptions,
  polarAreaChartOptions,
  radarChartOptions,
  simpleLabelTooltip,
  textLabelOptions,
  verticalBarsChartOptions,
} from '../../utils/Charts';

// The widget draws through the lazy chart wrapper: the options it hands over are captured and mounted with the real library below.
interface ChartProps {
  options: ApexOptions;
  series: ApexOptions['series'];
}
const widgetChart = vi.hoisted(() => ({ props: undefined as undefined | ChartProps }));
vi.mock('../../components/Chart', () => ({
  default: (props: ChartProps) => {
    widgetChart.props = props;
    return null;
  },
}));

interface ThemeOverrides {
  background?: { nav?: unknown };
  text?: { primary?: unknown };
}

const buildTheme = (overrides: ThemeOverrides = {}) => ({
  palette: {
    background: {
      nav: '#0a0a0a',
      ...overrides.background,
    },
    text: {
      primary: '#ffffff',
      ...overrides.text,
    },
  },
}) as Theme;

type TooltipCallback = (opts: {
  seriesIndex: number;
  w: { config: { labels: unknown[] } };
}) => string;

const renderTooltip = (theme: Theme, label: unknown) => {
  const callback = simpleLabelTooltip(theme) as unknown as TooltipCallback;
  return callback({
    seriesIndex: 0,
    w: { config: { labels: [label] } },
  });
};

describe('Charts utils', () => {
  describe('Function: simpleLabelTooltip()', () => {
    it('given a safe label and theme colors, should render them unchanged', () => {
      const theme = buildTheme();
      const html = renderTooltip(theme, 'Organization ABC');
      expect(html).toContain('Organization ABC');
      expect(html).toContain('#0a0a0a');
      expect(html).toContain('#ffffff');
    });

    it('given a malicious entity label (stored XSS payload), should escape it', () => {
      const theme = buildTheme();
      const maliciousLabel = '<img src=x onerror=alert(1)>';
      const html = renderTooltip(theme, maliciousLabel);
      expect(html).not.toContain(maliciousLabel);
      expect(html).not.toContain('<img');
      expect(html).toContain('&lt;img');
    });

    it('given a malicious theme background color (theme injection), should fall back to a safe value', () => {
      const theme = buildTheme({ background: { nav: '"><script>alert(1)</script>' } });
      const html = renderTooltip(theme, 'label');
      expect(html).not.toContain('<script>');
      expect(html).not.toContain('"><');
      expect(html).toContain('background: inherit');
    });

    it('given a malicious theme text color, should fall back to a safe value', () => {
      const theme = buildTheme({ text: { primary: '"><svg onload=alert(1)>' } });
      const html = renderTooltip(theme, 'label');
      expect(html).not.toContain('<svg');
      expect(html).not.toContain('"><');
      expect(html).toContain('color: inherit');
    });

    it('given a color value breaking out of the style attribute via a quote, should fall back to a safe value', () => {
      const theme = buildTheme({ text: { primary: '" onmouseover="alert(1)' } });
      const html = renderTooltip(theme, 'label');
      expect(html).not.toContain('" onmouseover="');
      expect(html).toContain('color: inherit');
    });

    it('given a color value trying to inject extra CSS declarations via a semicolon, should fall back to a safe value', () => {
      const theme = buildTheme({ background: { nav: 'red; background-image: url(https://evil.example/leak)' } });
      const html = renderTooltip(theme, 'label');
      expect(html).not.toContain('background-image');
      expect(html).toContain('background: inherit');
    });

    it('given a well-formed 6-digit hex color, should accept it', () => {
      const theme = buildTheme({ background: { nav: '#123abc' } });
      const html = renderTooltip(theme, 'label');
      expect(html).toContain('background: #123abc');
    });

    it('given an undefined label, should not throw and render an empty string', () => {
      const theme = buildTheme();
      expect(() => renderTooltip(theme, undefined)).not.toThrow();
    });

    it('given a non-string label (number), should coerce it to a string', () => {
      const theme = buildTheme();
      const html = renderTooltip(theme, 42);
      expect(html).toContain('42');
    });

    it('given undefined theme color values, should not throw', () => {
      const theme = buildTheme({
        background: { nav: undefined },
        text: { primary: undefined },
      });
      expect(() => renderTooltip(theme, 'label')).not.toThrow();
    });
  });

  describe('Function: donutChartOptions() legend.formatter', () => {
    it('given a malicious label, should escape it before ApexCharts renders it as legend innerHTML', () => {
      const theme = buildTheme();
      const maliciousLabel = '<img src=x onerror=alert(1)>';
      const options = donutChartOptions({
        theme,
        labels: [maliciousLabel],
      });
      const legendFormatter = options.legend?.formatter as (name: string) => string;
      const output = legendFormatter(maliciousLabel);
      expect(output).not.toContain('<img');
      expect(output).toContain('&lt;img');
    });
  });

  describe('Function: donutChartOptions() tooltip.y.title.formatter', () => {
    it('given a malicious label, should escape the series name before ApexCharts renders it as the default tooltip y-label innerHTML', () => {
      // Arrange
      const theme = buildTheme();
      const maliciousLabel = '<img src=x onerror=alert(1)>';
      const options = donutChartOptions({
        theme,
        labels: [maliciousLabel],
      });

      // Act: ApexCharts calls tooltip.y.title.formatter with the raw series name
      // (a copy of config.labels) then assigns the result to `ttYLabel.innerHTML`.
      const yTitleFormatter = (options.tooltip?.y as { title?: { formatter?: (name: string) => string } })?.title?.formatter as (name: string) => string;
      const output = yTitleFormatter(maliciousLabel);

      // Assert
      expect(output).not.toContain('<img');
      expect(output).toContain('&lt;img');
    });

    it('given a legitimate label containing an ampersand, should escape it once (no double-escaping across disjoint paths)', () => {
      // Arrange
      const theme = buildTheme();
      const options = donutChartOptions({
        theme,
        labels: ['R&D'],
      });

      // Act
      const yTitleFormatter = (options.tooltip?.y as { title?: { formatter?: (name: string) => string } })?.title?.formatter as (name: string) => string;
      const output = yTitleFormatter('R&D');

      // Assert: escaped exactly once so innerHTML renders "R&D", not "R&amp;D"; the shared series label adds its colon
      expect(output).toBe('R&amp;D: ');
    });
  });

  describe('Function: polarAreaChartOptions() tooltip.y.title.formatter', () => {
    it('given a malicious label, should escape the series name before ApexCharts renders it as the default tooltip y-label innerHTML', () => {
      // Arrange
      const theme = buildTheme();
      const maliciousLabel = '<img src=x onerror=alert(1)>';
      const options = polarAreaChartOptions(theme, [maliciousLabel]);

      // Act
      const yTitleFormatter = (options.tooltip?.y as { title?: { formatter?: (name: string) => string } })?.title?.formatter as (name: string) => string;
      const output = yTitleFormatter(maliciousLabel);

      // Assert
      expect(output).not.toContain('<img');
      expect(output).toContain('&lt;img');
    });
  });

  describe('Function: textLabelOptions()', () => {
    type TitleFormatter = (value: number | string, opts?: unknown) => string;
    const titleFormatter = textLabelOptions().tooltip.x.formatter as TitleFormatter;
    const axisContext = (globals: object) => ({ w: { globals } });

    it('given a vertical axis, should show the x axis label of the position as text', () => {
      const opts = axisContext({ xLabelFormatter: (value: number) => ['<b>Team</b>', 'R&D'][value - 1] });

      expect(titleFormatter(1, opts)).toBe('&lt;b&gt;Team&lt;/b&gt;');
      expect(titleFormatter(2, opts)).toBe('R&amp;D');
    });

    it('given a horizontal axis, should show the y axis label as text', () => {
      const opts = axisContext({
        isBarHorizontal: true,
        xLabelFormatter: () => 'not used',
        yLabelFormatters: [(value: string) => `<i>${value}</i>`],
      });

      expect(titleFormatter('Team', opts)).toBe('&lt;i&gt;Team&lt;/i&gt;');
    });

    it('given a multiline label, should join the lines as text', () => {
      const opts = axisContext({ xLabelFormatter: () => ['<b>Team</b>', 'R&D'] });

      expect(titleFormatter(1, opts)).toBe('&lt;b&gt;Team&lt;/b&gt; R&amp;D');
    });

    it('given no axis label formatter, should show the value as text', () => {
      expect(titleFormatter('<b>Team</b>')).toBe('&lt;b&gt;Team&lt;/b&gt;');
      expect(titleFormatter('Team', axisContext({}))).toBe('Team');
    });

    it('given a series name, should show it as text followed by a colon, and nothing for an empty name', () => {
      const seriesLabel = textLabelOptions().tooltip.y.title.formatter;

      expect(seriesLabel('<b>Team</b>')).toBe('&lt;b&gt;Team&lt;/b&gt;: ');
      expect(seriesLabel('')).toBe('');
    });

    it('given a legend name, should show it as text', () => {
      const legendLabel = textLabelOptions().legend.formatter;

      expect(legendLabel('<b>Team</b>')).toBe('&lt;b&gt;Team&lt;/b&gt;');
      expect(legendLabel('R&D')).toBe('R&amp;D');
    });
  });

  describe('Chart names rendered through ApexCharts', () => {
    const TAGGED_NAME = '<img src=x data-probe=1>';
    const PLAIN_NAME = 'Team R&D';

    type ChartType = 'line' | 'area' | 'bar' | 'radar';
    type Build = (categories: string[]) => {
      options: ApexOptions;
      type: ChartType;
    };

    const chartTheme = {
      palette: {
        mode: 'light',
        primary: { main: '#001bda' },
        text: {
          primary: '#000000',
          secondary: '#333333',
        },
        background: {
          paper: '#ffffff',
          nav: '#ffffff',
        },
      },
    } as unknown as Theme;

    const builders: Array<[string, Build]> = [
      ['lineChartOptions', () => ({
        options: lineChartOptions({
          theme: chartTheme,
          isTimeSeries: false,
        }),
        type: 'line',
      })],
      ['areaChartOptions', () => ({
        options: areaChartOptions(chartTheme),
        type: 'area',
      })],
      ['verticalBarsChartOptions', () => ({
        options: verticalBarsChartOptions({
          theme: chartTheme,
          legend: true,
        }),
        type: 'bar',
      })],
      ['horizontalBarsChartOptions', categories => ({
        options: horizontalBarsChartOptions({
          theme: chartTheme,
          legend: true,
          categories,
        }),
        type: 'bar',
      })],
      ['radarChartOptions', categories => ({
        options: radarChartOptions(chartTheme, categories),
        type: 'radar',
      })],
    ];
    const sharedTooltipBuilders = builders.filter(([name]) => ['lineChartOptions', 'areaChartOptions', 'verticalBarsChartOptions'].includes(name));

    interface SeriesPoint {
      x: number | string;
      y: number;
    }

    interface Series {
      name: string;
      data: Array<number | SeriesPoint>;
    }

    const mountChart = async (options: ApexOptions, type: ChartType, series: Series[], overrides: ApexOptions = {}) => {
      const host = document.createElement('div');
      document.body.appendChild(host);
      const chart = new ApexCharts(host, {
        ...options,
        ...overrides,
        chart: {
          ...options.chart,
          type,
          width: 400,
          height: 300,
          animations: { enabled: false },
        },
        legend: {
          ...options.legend,
          show: true,
        },
        series,
      } as ApexOptions);
      await chart.render();
      return {
        host,
        chart,
      };
    };

    const mountBuilt = (build: Build, categories: string[], seriesNames: string[], sharedTooltip = false) => {
      const { options, type } = build(categories);
      return mountChart(options, type, seriesNames.map((name, index) => ({
        name,
        data: categories.map((_, point) => index + point + 3),
      })), {
        // The builders' own tooltip options stay, the shared tooltip is switched on beside them.
        ...(sharedTooltip && {
          tooltip: {
            ...options.tooltip,
            shared: true,
            intersect: false,
          },
        }),
        xaxis: {
          ...options.xaxis,
          ...(type === 'radar' ? {} : { categories }),
        },
      });
    };

    interface DrawSeriesTextsArgs {
      ttItems: HTMLElement[];
      i: number;
      j: number;
      shared: boolean;
    }

    interface TooltipInternals {
      tooltip: {
        ttItems: HTMLElement[];
        tooltipRect: object;
        tooltipLabels: { drawSeriesTexts: (args: DrawSeriesTextsArgs) => void };
      };
    }

    // ApexCharts writes the tooltip title and series labels of a data point with the call a hover makes.
    // Written against apexcharts 4.7.0 (modules/tooltip/Labels.js, Tooltip.js): on an upgrade, check that
    // drawSeriesTexts takes these arguments, that tooltipRect is the only measure it needs from the
    // layout (happy-dom has none), and that the title and the labels are written with innerHTML.
    const hoverPoint = (chart: ApexCharts, host: HTMLElement, point = 0, shared = false) => {
      const { tooltip } = (chart as unknown as { w: { globals: TooltipInternals } }).w.globals;
      tooltip.tooltipRect = {};
      tooltip.tooltipLabels.drawSeriesTexts({
        ttItems: tooltip.ttItems,
        i: 0,
        j: point,
        shared,
      });
      return host.querySelector('.apexcharts-tooltip') as HTMLElement;
    };

    // Elements carrying the data attribute exist only when a name is written as markup.
    const probeElements = (root: ParentNode) => root.querySelectorAll('[data-probe]');
    const text = (root: ParentNode, selector: string) => root.querySelector(selector)!.textContent;
    const yLabels = (tooltip: HTMLElement) => Array.from(tooltip.querySelectorAll('.apexcharts-tooltip-text-y-label')).map(label => label.textContent);

    afterEach(() => {
      document.body.innerHTML = '';
      widgetChart.props = undefined;
    });

    describe.each(builders)('%s', (_name, build) => {
      it('given a tagged series name, should show it as text in the legend', async () => {
        const { host } = await mountBuilt(build, ['Category'], [TAGGED_NAME, 'Second']);
        const legend = host.querySelector('.apexcharts-legend') as HTMLElement;

        expect(legend.textContent).toContain(TAGGED_NAME);
        expect(probeElements(legend).length).toBe(0);
      });

      it('given a tagged series name, should show it as text in the tooltip', async () => {
        const { host, chart } = await mountBuilt(build, ['Category'], [TAGGED_NAME, 'Second']);
        const tooltip = hoverPoint(chart, host);

        expect(text(tooltip, '.apexcharts-tooltip-text-y-label')).toContain(TAGGED_NAME);
        expect(probeElements(tooltip).length).toBe(0);
      });

      it('given a tagged category name, should show it as text in the tooltip title', async () => {
        const { host, chart } = await mountBuilt(build, [TAGGED_NAME], ['First', 'Second']);
        const tooltip = hoverPoint(chart, host);

        expect(text(tooltip, '.apexcharts-tooltip-title')).toContain(TAGGED_NAME);
        expect(probeElements(tooltip).length).toBe(0);
      });

      it('given several categories, should title the tooltip with the hovered category and not its position', async () => {
        const { host, chart } = await mountBuilt(build, ['Alpha', 'Bravo', 'Charlie'], ['First', 'Second']);
        const tooltip = hoverPoint(chart, host, 1);

        expect(text(tooltip, '.apexcharts-tooltip-title')).toBe('Bravo');
      });

      it('given plain names, should show their visible characters in the legend and the tooltip', async () => {
        const { host, chart } = await mountBuilt(build, [PLAIN_NAME], [PLAIN_NAME, 'Second']);
        const tooltip = hoverPoint(chart, host);

        expect(text(host, '.apexcharts-legend')).toContain(PLAIN_NAME);
        expect(text(tooltip, '.apexcharts-tooltip-text-y-label')).toContain(PLAIN_NAME);
        expect(text(tooltip, '.apexcharts-tooltip-title')).toContain(PLAIN_NAME);
      });
    });

    describe.each(sharedTooltipBuilders)('%s with a shared tooltip', (_name, build) => {
      it('given two tagged series names, should show both as text', async () => {
        const { host, chart } = await mountBuilt(build, ['Category'], [TAGGED_NAME, `${TAGGED_NAME}2`], true);
        const tooltip = hoverPoint(chart, host, 0, true);

        expect(yLabels(tooltip)).toEqual([`${TAGGED_NAME}: `, `${TAGGED_NAME}2: `]);
        expect(probeElements(tooltip).length).toBe(0);
      });
    });

    describe.each([
      ['donutChartOptions', 'donut', (labels: string[]) => donutChartOptions({
        theme: chartTheme,
        labels,
      })],
      ['polarAreaChartOptions', 'polarArea', (labels: string[]) => polarAreaChartOptions(chartTheme, labels)],
    ] as Array<[string, 'donut' | 'polarArea', (labels: string[]) => ApexOptions]>)('%s', (_name, type, build) => {
      const mountPie = async (label: string) => {
        const options = build([label, 'Second']);
        const host = document.createElement('div');
        document.body.appendChild(host);
        const chart = new ApexCharts(host, {
          ...options,
          chart: {
            ...options.chart,
            type,
            width: 400,
            height: 300,
            animations: { enabled: false },
          },
          series: [3, 4],
        } as ApexOptions);
        await chart.render();
        return {
          host,
          options,
        };
      };

      // The visible tooltip of these charts is the custom one: the markup it builds is read back as the browser shows it.
      const visibleTooltip = (options: ApexOptions, label: string) => {
        const custom = options.tooltip?.custom as unknown as (opts: {
          seriesIndex: number;
          w: { config: { labels: string[] } };
        }) => string;
        const element = document.createElement('div');
        element.innerHTML = custom({
          seriesIndex: 0,
          w: { config: { labels: [label, 'Second'] } },
        });
        return element;
      };

      it('given a plain name, should show it unchanged in the legend and the tooltip', async () => {
        const { host, options } = await mountPie(PLAIN_NAME);

        expect(text(host, '.apexcharts-legend-text')).toBe(PLAIN_NAME);
        expect(visibleTooltip(options, PLAIN_NAME).textContent!.trim()).toBe(PLAIN_NAME);
      });

      it('given a tagged name, should show it as text in the legend and the tooltip', async () => {
        const { host, options } = await mountPie(TAGGED_NAME);
        const tooltip = visibleTooltip(options, TAGGED_NAME);

        expect(text(host, '.apexcharts-legend-text')).toBe(TAGGED_NAME);
        expect(probeElements(host.querySelector('.apexcharts-legend')!).length).toBe(0);
        expect(tooltip.textContent!.trim()).toBe(TAGGED_NAME);
        expect(probeElements(tooltip).length).toBe(0);
      });

      it('given the shared helpers, should write names with the legend and series label formatters of the other charts', () => {
        const options = build([PLAIN_NAME]);
        const shared = textLabelOptions();

        expect(options.legend?.formatter).toBe(shared.legend.formatter);
        expect(options.tooltip?.y).toBe(shared.tooltip.y);
      });
    });

    describe('Function: lineChartOptions() on a time axis', () => {
      it('given a formatter returning a tagged string, should show the formatter output once as text in the tooltip title', async () => {
        const options = lineChartOptions({
          theme: chartTheme,
          isTimeSeries: true,
          xFormatter: () => TAGGED_NAME,
        });
        const { host, chart } = await mountChart(options, 'line', [{
          name: 'First',
          data: [{
            x: 1700000000000,
            y: 3,
          }, {
            x: 1700086400000,
            y: 4,
          }],
        }, {
          name: 'Second',
          data: [{
            x: 1700000000000,
            y: 5,
          }, {
            x: 1700086400000,
            y: 6,
          }],
        }]);
        const tooltip = hoverPoint(chart, host);

        expect(text(tooltip, '.apexcharts-tooltip-title')).toBe(TAGGED_NAME);
        expect(probeElements(tooltip).length).toBe(0);
      });
    });

    describe('Component: PostureRadarWidget', () => {
      const widgetSeries = [
        {
          label: TAGGED_NAME,
          data: [{
            label: TAGGED_NAME,
            key: 'first',
            value: 5,
          }],
        },
        {
          label: 'Second',
          data: [{
            label: TAGGED_NAME,
            key: 'first',
            value: 3,
          }],
        },
      ] as unknown as EsSeries[];

      const mountWidget = async () => {
        render(createElement(
          IntlProvider,
          {
            locale: 'en',
            onError: () => {},
          },
          createElement(PostureRadarWidget, {
            widgetId: 'widget',
            widgetConfig: { field: 'field' } as unknown as StructuralHistogramWidget,
            series: widgetSeries,
          }),
        ));
        const { options, series } = widgetChart.props!;
        return mountChart(options, 'radar', series as Series[]);
      };

      it('given a tagged series name, should show it as text in the legend and the tooltip', async () => {
        const { host, chart } = await mountWidget();
        const tooltip = hoverPoint(chart, host);

        expect(text(host, '.apexcharts-legend')).toContain(TAGGED_NAME);
        expect(probeElements(host.querySelector('.apexcharts-legend')!).length).toBe(0);
        expect(text(tooltip, '.apexcharts-tooltip-text-y-label')).toContain(TAGGED_NAME);
        expect(probeElements(tooltip).length).toBe(0);
      });

      it('given a tagged category name, should show it as text in the tooltip title', async () => {
        const { host, chart } = await mountWidget();
        const tooltip = hoverPoint(chart, host);

        expect(text(tooltip, '.apexcharts-tooltip-title')).toContain(TAGGED_NAME);
        expect(probeElements(tooltip).length).toBe(0);
      });
    });
  });
});
