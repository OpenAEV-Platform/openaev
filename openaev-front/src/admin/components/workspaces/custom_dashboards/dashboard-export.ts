import { toBlob } from 'html-to-image';

import { exportPixelRatio } from '../../../../utils/exportPixelRatio';
import { download } from '../../../../utils/utils';

export type DashboardFormat = 'png' | 'pdf';

const WIDGET_READY_TIMEOUT_MS = 30_000;
export const CAPTURE_TIMEOUT_MS = 30_000;

const getAbortError = (signal: AbortSignal) => (
  signal.reason instanceof Error
    ? signal.reason
    : new Error('Dashboard export cancelled')
);

const waitForWidgets = async (grid: HTMLElement, count: number, signal: AbortSignal) => {
  signal.throwIfAborted();
  const deadline = Date.now() + WIDGET_READY_TIMEOUT_MS;
  const fonts = document.fonts?.ready;
  let fontsReady = !fonts;
  fonts?.then(() => {
    fontsReady = true;
  });
  let readySince = 0;
  let lastChange = Date.now();
  // ApexCharts animates SVG geometry and count-up widgets update text nodes.
  const observer = new MutationObserver(() => {
    lastChange = Date.now();
  });
  observer.observe(grid, {
    subtree: true,
    childList: true,
    characterData: true,
    attributeFilter: ['d', 'transform', 'width', 'height', 'x', 'y', 'r', 'stroke-dashoffset'],
  });
  let timer: ReturnType<typeof setInterval> | undefined;
  let onAbort: (() => void) | undefined;
  try {
    await new Promise<void>((resolve, reject) => {
      onAbort = () => {
        reject(getAbortError(signal));
      };
      signal.addEventListener('abort', onAbort, { once: true });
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
    if (onAbort) signal.removeEventListener('abort', onAbort);
    observer.disconnect();
  }
};

// AttackFlow rects enter by animating width, height, and y up to the attributes already on the
// rect (fill="freeze"). The export clone restarts that timeline at the first frame, so those
// animates are left out of the clone and the rect's final geometry is what gets captured.
const isAttackFlowRectEntranceAnimate = (node: Element) => {
  const attributeName = node.getAttribute('attributeName');
  return node.localName === 'animate'
    && (attributeName === 'width' || attributeName === 'height' || attributeName === 'y')
    && node.parentElement?.localName === 'rect'
    && node.getAttribute('fill') === 'freeze';
};

const includeInExport = (node: HTMLElement) => {
  if (!(node instanceof Element)) return true;
  if (node.classList.contains('react-resizable-handle')) return false;
  if (isAttackFlowRectEntranceAnimate(node)) return false;
  // Only remove controls beside the widget heading. Metric buttons are content.
  return !(node.matches('.noDrag, button, svg, [role="button"]')
    && node.parentElement?.firstElementChild?.matches('.MuiTypography-h4'));
};

// html-to-image keeps each virtual row's translateY and drops the scroller's scrollTop, so a
// scrolled list exports blank. The style tag sits inside the grid and is cloned into the
// standalone SVG, where :root is that svg and foreignObject is its direct child. The selector
// matches nothing in the live document. top !important overrides the computed top copied onto
// the position:relative list and shifts the mounted rows back into view.
const VIRTUAL_LIST_EXPORT_PREFIX = 'data-export-virtual-list-';

const isVirtualRow = (child: Element) => (
  child instanceof HTMLElement
  && child.getAttribute('role') === 'listitem'
  && child.style.transform.includes('translateY(')
);

type ScrolledVirtualList = {
  list: HTMLElement;
  offset: number;
};

const scrolledVirtualLists = (grid: HTMLElement) => {
  const found: ScrolledVirtualList[] = [];
  for (const list of grid.querySelectorAll<HTMLElement>('[role="list"]')) {
    if (!(list instanceof HTMLElement) || list.style.position !== 'relative') continue;
    if (!Array.from(list.children).some(isVirtualRow)) continue;
    const scroller = list.parentElement;
    if (!(scroller instanceof HTMLElement)) continue;
    const offset = scroller.scrollTop;
    if (!Number.isFinite(offset) || offset <= 0) continue;
    found.push({
      list,
      offset,
    });
  }
  return found;
};

const installVirtualListExportOffset = (grid: HTMLElement) => {
  const scrolled = scrolledVirtualLists(grid);
  if (scrolled.length === 0) return () => {};
  const rules: string[] = [];
  const markers = scrolled.map((entry, index) => {
    const name = `${VIRTUAL_LIST_EXPORT_PREFIX}${index}`;
    const previous = entry.list.getAttribute(name);
    entry.list.setAttribute(name, '');
    rules.push(`:root > foreignObject [${name}] { top: -${entry.offset}px !important; }`);
    return {
      list: entry.list,
      name,
      previous,
    };
  });
  const style = document.createElement('style');
  style.textContent = rules.join('\n');
  grid.append(style);
  return () => {
    style.remove();
    markers.forEach((marker) => {
      if (marker.previous === null) marker.list.removeAttribute(marker.name);
      else marker.list.setAttribute(marker.name, marker.previous);
    });
  };
};

const captureGrid = async (grid: HTMLElement, backgroundColor: string, signal: AbortSignal) => {
  signal.throwIfAborted();
  // ApexCharts legends use data: attributes that need a bound XML prefix.
  const addNamespace = !grid.hasAttribute('xmlns:data');
  if (addNamespace) grid.setAttribute('xmlns:data', 'ApexChartsNS');
  let timer: ReturnType<typeof setTimeout> | undefined;
  let onAbort: (() => void) | undefined;
  let clearListExport: (() => void) | undefined;
  try {
    const png = await new Promise<Blob | null>((resolve, reject) => {
      onAbort = () => {
        reject(getAbortError(signal));
      };
      signal.addEventListener('abort', onAbort, { once: true });
      timer = setTimeout(() => {
        reject(new Error('Dashboard capture timed out'));
      }, CAPTURE_TIMEOUT_MS);
      const width = grid.scrollWidth;
      const height = grid.scrollHeight;
      clearListExport = installVirtualListExportOffset(grid);
      Promise.resolve(toBlob(grid, {
        backgroundColor,
        width,
        height,
        pixelRatio: exportPixelRatio(width, height),
        filter: includeInExport,
      })).then(resolve, reject);
    });
    if (!png) throw new Error('Empty dashboard capture');
    return png;
  } finally {
    clearListExport?.();
    clearTimeout(timer);
    if (onAbort) signal.removeEventListener('abort', onAbort);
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
  const png = await captureGrid(grid, backgroundColor, signal);
  signal.throwIfAborted();
  const file = format === 'pdf' ? await toPdf(png) : png;
  signal.throwIfAborted();
  const stem = Array.from(name.replace(/[<>:"/\\|?*\p{Cc}]/gu, '_').trim())
    .slice(0, 60).join('').replace(/[. ]+$/, '') || 'dashboard';
  const reserved = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)/i.test(stem);
  download(file, `${reserved ? '_' : ''}${stem}.${format}`, file.type);
};
