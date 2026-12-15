import { toBlob } from 'html-to-image';

import { download } from '../../../../utils/utils';

export type DashboardFormat = 'png' | 'pdf';

const waitForWidgets = async (grid: HTMLElement, count: number, signal: AbortSignal) => {
  const deadline = Date.now() + 30000;
  const fonts = document.fonts?.ready;
  let fontsReady = !fonts;
  fonts?.then(() => { fontsReady = true; });
  let readySince = 0;
  let lastChange = Date.now();
  // ApexCharts animates SVG geometry and count-up widgets update text nodes.
  const observer = new MutationObserver(() => { lastChange = Date.now(); });
  observer.observe(grid, {
    subtree: true,
    childList: true,
    characterData: true,
    attributeFilter: ['d', 'transform', 'width', 'height', 'x', 'y', 'r', 'stroke-dashoffset'],
  });
  let timer: ReturnType<typeof setInterval> | undefined;
  try {
    await new Promise<void>((resolve, reject) => {
      timer = setInterval(() => {
        const now = Date.now();
        if (signal.aborted || now >= deadline) {
          reject(new Error('Dashboard rendering cancelled or timed out'));
          return;
        }
        if (grid.querySelectorAll('[data-widget-mounted]').length !== count
          || grid.querySelector('[aria-busy="true"]') || !fontsReady || document.fonts?.status === 'loading') {
          readySince = 0;
          return;
        }
        // Rounded counts can pause between frames during the 1400 ms easing curve.
        readySince ||= now;
        if (now - readySince >= 1500 && now - lastChange >= 300) resolve();
      }, 100);
    });
  } finally {
    clearInterval(timer);
    observer.disconnect();
  }
};

const includeInExport = (node: HTMLElement) => {
  if (!(node instanceof Element)) return true;
  if (node.classList.contains('react-resizable-handle')) return false;
  // Only remove controls beside the widget heading. Metric buttons are content.
  return !(node.matches('.noDrag, button, svg, [role="button"]')
    && node.parentElement?.firstElementChild?.matches('.MuiTypography-h4'));
};

const captureGrid = async (grid: HTMLElement, backgroundColor: string) => {
  // ApexCharts legends use data: attributes that need a bound XML prefix.
  const addNamespace = !grid.hasAttribute('xmlns:data');
  if (addNamespace) grid.setAttribute('xmlns:data', 'ApexChartsNS');
  try {
    const png = await toBlob(grid, {
      backgroundColor,
      width: grid.scrollWidth,
      height: grid.scrollHeight,
      filter: includeInExport,
    });
    if (!png) throw new Error('Empty dashboard capture');
    return png;
  } finally {
    if (addNamespace) grid.removeAttribute('xmlns:data');
  }
};

const toPdf = async (png: Blob) => {
  const { PDFDocument } = await import('pdf-lib');
  const pdf = await PDFDocument.create();
  const image = await pdf.embedPng(await png.arrayBuffer());
  const { width, height } = image.scale(1);
  const page = pdf.addPage([width, height]);
  page.drawImage(image, {
    x: 0,
    y: 0,
    width,
    height,
  });
  return new Blob([new Uint8Array(await pdf.save())], { type: 'application/pdf' });
};

export const exportDashboard = async (
  grid: HTMLElement,
  count: number,
  name: string,
  format: DashboardFormat,
  backgroundColor: string,
  signal: AbortSignal,
) => {
  await waitForWidgets(grid, count, signal);
  signal.throwIfAborted();
  const png = await captureGrid(grid, backgroundColor);
  signal.throwIfAborted();
  const file = format === 'pdf' ? await toPdf(png) : png;
  signal.throwIfAborted();
  const stem = Array.from(name.replace(/[<>:"/\\|?*\p{Cc}]/gu, '_').trim())
    .slice(0, 60).join('').replace(/[. ]+$/, '') || 'dashboard';
  const reserved = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)/i.test(stem);
  download(file, `${reserved ? '_' : ''}${stem}.${format}`, file.type);
};
