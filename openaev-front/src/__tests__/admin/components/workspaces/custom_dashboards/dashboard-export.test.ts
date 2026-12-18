import { toBlob } from 'html-to-image';
import { PDFDict, PDFDocument, PDFName, PDFStream } from 'pdf-lib';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CAPTURE_TIMEOUT_MS, type DashboardFormat, exportDashboard } from '../../../../../admin/components/workspaces/custom_dashboards/dashboard-export';
import { MAX_EXPORT_PIXELS, MAX_EXPORT_SIDE } from '../../../../../utils/exportPixelRatio';
import { download } from '../../../../../utils/utils';

vi.mock('html-to-image', () => ({ toBlob: vi.fn() }));
vi.mock('../../../../../utils/utils', () => ({ download: vi.fn() }));

// A two-pixel RGB image, red then blue.
const bytes = Uint8Array.from(atob('iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAIAAAB7QOjdAAAADUlEQVR4nGP4zwAE/wEHAAH/4iOeWQAAAABJRU5ErkJggg=='), c => c.charCodeAt(0));
const png = new Blob([bytes], { type: 'image/png' });

const capture = async (grid: HTMLElement, format: DashboardFormat, signal = new AbortController().signal) => {
  const result = exportDashboard(grid, 1, 'Ops:East/West', format, '#123456', signal);
  await vi.advanceTimersByTimeAsync(0);
  vi.advanceTimersByTime(2000);
  await result;
};

const setScrollSize = (grid: HTMLElement, width: number, height: number) => {
  Object.defineProperties(grid, {
    scrollWidth: {
      value: width,
      configurable: true,
    },
    scrollHeight: {
      value: height,
      configurable: true,
    },
  });
};

const LIST_EXPORT_PREFIX = 'data-export-virtual-list-';

const trackScrollTop = (scroller: HTMLElement, value: number) => {
  let current = value;
  const writes: number[] = [];
  Object.defineProperty(scroller, 'scrollTop', {
    configurable: true,
    get: () => current,
    set: (next: number) => {
      writes.push(Number(next));
      current = Number(next);
    },
  });
  return writes;
};

const mountVirtualList = (scrollTop: number, starts: number[], id: string) => {
  const scroller = document.createElement('div');
  scroller.style.overflow = 'auto';
  const scrollerWrites = trackScrollTop(scroller, scrollTop);
  const list = document.createElement('div');
  list.id = id;
  list.setAttribute('role', 'list');
  list.style.position = 'relative';
  const listWrites = trackScrollTop(list, 0);
  const rows = starts.map((start) => {
    const row = document.createElement('div');
    row.setAttribute('role', 'listitem');
    row.style.position = 'absolute';
    row.style.top = '0px';
    row.style.transform = `translateY(${start}px)`;
    row.textContent = `row-${start}`;
    list.append(row);
    return row;
  });
  scroller.append(list);
  return {
    scroller,
    list,
    rows,
    scrollerWrites,
    listWrites,
  };
};

const exportMarker = (element: Element) => (
  element.getAttributeNames().find(name => name.startsWith(LIST_EXPORT_PREFIX)) ?? null
);

// html-to-image inlines computed top without !important and serializes the clone under svg > foreignObject.
const standaloneListExport = (source: HTMLElement) => {
  const svgNs = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(svgNs, 'svg');
  const foreignObject = document.createElementNS(svgNs, 'foreignObject');
  const clone = source.cloneNode(true) as HTMLElement;
  clone.querySelectorAll<HTMLElement>('[role="list"]').forEach((list) => {
    if (list.style.position === 'relative') list.style.setProperty('top', '0px');
  });
  foreignObject.append(clone);
  svg.append(foreignObject);
  const parsed = new DOMParser().parseFromString(new XMLSerializer().serializeToString(svg), 'image/svg+xml');
  const top = (id: string) => {
    const list = parsed.getElementById(id);
    return list ? getComputedStyle(list).top : null;
  };
  const row = parsed.getElementById('list-a')?.querySelector('[role="listitem"]');
  return {
    a: top('list-a'),
    b: top('list-b'),
    zero: top('list-zero'),
    plain: top('plain-list'),
    menu: top('menu-list'),
    inlineTop: parsed.getElementById('list-a') instanceof HTMLElement
      ? (parsed.getElementById('list-a') as HTMLElement).style.top
      : '',
    rowTransform: row instanceof HTMLElement ? row.style.transform : '',
  };
};

describe('dashboard export', () => {
  let grid: HTMLDivElement;
  beforeEach(() => {
    vi.useFakeTimers();
    grid = document.createElement('div');
    grid.innerHTML = '<div data-widget-mounted><div><h4 class="MuiTypography-h4">Title</h4><span>Sample</span><button>Edit</button></div><button>42</button><span class="react-resizable-handle"></span></div>';
    setScrollSize(grid, 800, 1200);
    vi.mocked(toBlob).mockResolvedValue(png);
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    vi.resetAllMocks();
  });

  it('keeps titles, badges and metrics while capturing the full grid as PNG', async () => {
    // Arrange
    const controller = new AbortController();
    const addListenerSpy = vi.spyOn(controller.signal, 'addEventListener');
    const removeListenerSpy = vi.spyOn(controller.signal, 'removeEventListener');
    vi.mocked(toBlob).mockImplementationOnce(async (node) => {
      expect(node.getAttribute('xmlns:data')).toBe('ApexChartsNS');
      return png;
    });

    // Act
    await capture(grid, 'png', controller.signal);

    // Assert
    expect(grid.hasAttribute('xmlns:data')).toBe(false);
    expect(vi.getTimerCount()).toBe(0);
    expect(addListenerSpy).toHaveBeenCalled();
    expect(removeListenerSpy).toHaveBeenCalledTimes(addListenerSpy.mock.calls.length);
    for (const [event, listener] of addListenerSpy.mock.calls) {
      expect(removeListenerSpy).toHaveBeenCalledWith(event, listener);
    }
    const options = vi.mocked(toBlob).mock.calls[0][1]!;
    expect(options).toMatchObject({
      width: 800,
      height: 1200,
      backgroundColor: '#123456',
    });
    const elements = Array.from(grid.querySelectorAll<HTMLElement>('h4, span, button'));
    expect(elements.filter(options.filter!).map(el => el.textContent)).toEqual(['Title', 'Sample', '42']);
    expect(download).toHaveBeenCalledWith(png, 'Ops_East_West.png', 'image/png');
    const file = vi.mocked(download).mock.calls[0][0] as Blob;
    expect(new Uint8Array(await file.arrayBuffer())).toEqual(bytes);
  });

  it('embeds the PNG on one proportional PDF page and preserves a preexisting namespace', async () => {
    grid.setAttribute('xmlns:data', 'original');
    await capture(grid, 'pdf');
    expect(grid.getAttribute('xmlns:data')).toBe('original');
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(download).toHaveBeenCalledWith(expect.any(Blob), 'Ops_East_West.pdf', 'application/pdf');
    const file = vi.mocked(download).mock.calls[0][0] as Blob;
    expect(file.type).toBe('application/pdf');
    const pdf = await PDFDocument.load(await file.arrayBuffer());
    expect(pdf.getPageCount()).toBe(1);
    const page = pdf.getPage(0);
    expect(page.getWidth() / page.getHeight()).toBe(2);
    const objects = page.node.Resources()!.lookup(PDFName.of('XObject'), PDFDict);
    expect(objects.keys()).toHaveLength(1);
    const image = objects.lookup(objects.keys()[0], PDFStream);
    expect(image.dict.get(PDFName.of('Subtype'))).toBe(PDFName.of('Image'));
  });

  it('cleans up the namespace on rejection or null capture and skips invalid PDFs', async () => {
    vi.mocked(toBlob).mockRejectedValueOnce(new Error('failed')).mockResolvedValueOnce(null).mockResolvedValueOnce(new Blob(['invalid']));
    await expect(capture(grid, 'png')).rejects.toThrow('failed');
    expect(grid.hasAttribute('xmlns:data')).toBe(false);
    expect(vi.getTimerCount()).toBe(0);
    await expect(capture(grid, 'png')).rejects.toThrow();
    expect(grid.hasAttribute('xmlns:data')).toBe(false);
    expect(vi.getTimerCount()).toBe(0);
    await expect(capture(grid, 'pdf')).rejects.toBeDefined();
    expect(download).not.toHaveBeenCalled();
  });

  it('times out a stalled toBlob capture and cleans up timers, listeners and temporary namespace', async () => {
    // Arrange
    const controller = new AbortController();
    const addListenerSpy = vi.spyOn(controller.signal, 'addEventListener');
    const removeListenerSpy = vi.spyOn(controller.signal, 'removeEventListener');
    const stalled = Promise.withResolvers<Blob | null>();
    vi.mocked(toBlob).mockReturnValueOnce(stalled.promise);

    // Act
    const result = exportDashboard(grid, 1, 'Ops:East/West', 'png', '#123456', controller.signal);
    result.catch(() => undefined);
    await vi.advanceTimersByTimeAsync(2000);

    // Assert in-flight state
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(grid.getAttribute('xmlns:data')).toBe('ApexChartsNS');
    expect(vi.getTimerCount()).toBe(1);

    // Act timeout
    await vi.advanceTimersByTimeAsync(CAPTURE_TIMEOUT_MS);
    await expect(result).rejects.toThrow('Dashboard capture timed out');
    stalled.reject(new Error('late failure'));
    await Promise.resolve();

    // Assert cleanup
    expect(grid.hasAttribute('xmlns:data')).toBe(false);
    expect(vi.getTimerCount()).toBe(0);
    expect(addListenerSpy).toHaveBeenCalled();
    expect(removeListenerSpy).toHaveBeenCalledTimes(addListenerSpy.mock.calls.length);
    for (const [event, listener] of addListenerSpy.mock.calls) {
      expect(removeListenerSpy).toHaveBeenCalledWith(event, listener);
    }
    expect(download).not.toHaveBeenCalled();
  });

  it('cancels a stalled toBlob capture on abort and cleans up timers, listeners and temporary namespace', async () => {
    // Arrange
    const controller = new AbortController();
    const addListenerSpy = vi.spyOn(controller.signal, 'addEventListener');
    const removeListenerSpy = vi.spyOn(controller.signal, 'removeEventListener');
    const stalled = Promise.withResolvers<Blob | null>();
    vi.mocked(toBlob).mockReturnValueOnce(stalled.promise);

    // Act
    const result = exportDashboard(grid, 1, 'Ops:East/West', 'png', '#123456', controller.signal);
    result.catch(() => undefined);
    await vi.advanceTimersByTimeAsync(2000);

    // Assert in-flight state
    expect(toBlob).toHaveBeenCalledTimes(1);
    expect(grid.getAttribute('xmlns:data')).toBe('ApexChartsNS');
    expect(vi.getTimerCount()).toBe(1);

    // Act abort before timeout
    controller.abort();
    await expect(result).rejects.toThrow();
    stalled.resolve(png);
    await Promise.resolve();

    // Assert cleanup
    expect(grid.hasAttribute('xmlns:data')).toBe(false);
    expect(vi.getTimerCount()).toBe(0);
    expect(addListenerSpy).toHaveBeenCalled();
    for (const [event, listener] of addListenerSpy.mock.calls) {
      expect(removeListenerSpy).toHaveBeenCalledWith(event, listener);
    }
    expect(download).not.toHaveBeenCalled();
  });

  it('retains full scroll dimensions and uses full DPR up to 2 for normal-sized dashboards', async () => {
    vi.stubGlobal('devicePixelRatio', 2);
    setScrollSize(grid, 800, 1200);

    await capture(grid, 'png');

    const options = vi.mocked(toBlob).mock.calls[0][1]!;
    expect(options).toMatchObject({
      width: 800,
      height: 1200,
      pixelRatio: 2,
    });
  });

  it('bounds pixelRatio by pixel area at DPR 2 for a large 4000x5000 dashboard while retaining full scroll dimensions', async () => {
    vi.stubGlobal('devicePixelRatio', 2);
    setScrollSize(grid, 4000, 5000);

    await capture(grid, 'png');

    const options = vi.mocked(toBlob).mock.calls[0][1]!;
    const expectedRatio = Math.sqrt(MAX_EXPORT_PIXELS / (4000 * 5000));
    expect(options.width).toBe(4000);
    expect(options.height).toBe(5000);
    expect(options.pixelRatio).toBeCloseTo(expectedRatio, 10);
    expect(options.pixelRatio).toBeLessThan(2);
    expect(options.pixelRatio).toBeLessThan(MAX_EXPORT_SIDE / 5000);
    expect(Math.floor(4000 * options.pixelRatio!)).toBeLessThanOrEqual(MAX_EXPORT_SIDE);
    expect(Math.floor(5000 * options.pixelRatio!)).toBeLessThanOrEqual(MAX_EXPORT_SIDE);
    expect(Math.floor(4000 * options.pixelRatio!) * Math.floor(5000 * options.pixelRatio!)).toBeLessThanOrEqual(MAX_EXPORT_PIXELS);
  });

  it('omits AttackFlow rect entrance animations from the export clone so final geometry remains', async () => {
    // Arrange: rect attributes are the settled geometry; SMIL grows width, height, and y into them.
    const svgNs = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(svgNs, 'svg');
    svg.setAttribute('class', 'noDrag');
    const track = document.createElementNS(svgNs, 'rect');
    track.setAttribute('x', '98.5');
    track.setAttribute('y', '52');
    track.setAttribute('width', '3');
    track.setAttribute('height', '104');
    const halo = document.createElementNS(svgNs, 'rect');
    halo.setAttribute('x', '96.5');
    halo.setAttribute('y', '76');
    halo.setAttribute('width', '7');
    halo.setAttribute('height', '80');
    const entranceHeight = document.createElementNS(svgNs, 'animate');
    entranceHeight.setAttribute('attributeName', 'height');
    entranceHeight.setAttribute('values', '0;80');
    entranceHeight.setAttribute('fill', 'freeze');
    const entranceY = document.createElementNS(svgNs, 'animate');
    entranceY.setAttribute('attributeName', 'y');
    entranceY.setAttribute('values', '156;76');
    entranceY.setAttribute('fill', 'freeze');
    halo.append(entranceHeight, entranceY);
    const gauge = document.createElementNS(svgNs, 'rect');
    gauge.setAttribute('x', '80');
    gauge.setAttribute('y', '188');
    gauge.setAttribute('width', '40');
    gauge.setAttribute('height', '5');
    const entranceWidth = document.createElementNS(svgNs, 'animate');
    entranceWidth.setAttribute('attributeName', 'width');
    entranceWidth.setAttribute('values', '0;40');
    entranceWidth.setAttribute('fill', 'freeze');
    gauge.append(entranceWidth);
    const beam = document.createElementNS(svgNs, 'path');
    const dash = document.createElementNS(svgNs, 'animate');
    dash.setAttribute('attributeName', 'stroke-dashoffset');
    dash.setAttribute('repeatCount', 'indefinite');
    beam.append(dash);
    const dot = document.createElementNS(svgNs, 'circle');
    const pulse = document.createElementNS(svgNs, 'animate');
    pulse.setAttribute('attributeName', 'r');
    pulse.setAttribute('repeatCount', 'indefinite');
    const fade = document.createElementNS(svgNs, 'animate');
    fade.setAttribute('attributeName', 'opacity');
    fade.setAttribute('repeatCount', 'indefinite');
    const motion = document.createElementNS(svgNs, 'animateMotion');
    dot.append(pulse, fade, motion);
    const shift = document.createElementNS(svgNs, 'rect');
    shift.setAttribute('x', '12');
    shift.setAttribute('width', '4');
    const entranceX = document.createElementNS(svgNs, 'animate');
    entranceX.setAttribute('attributeName', 'x');
    entranceX.setAttribute('values', '0;12');
    entranceX.setAttribute('fill', 'freeze');
    shift.append(entranceX);
    const looping = document.createElementNS(svgNs, 'rect');
    looping.setAttribute('width', '12');
    const loopingWidth = document.createElementNS(svgNs, 'animate');
    loopingWidth.setAttribute('attributeName', 'width');
    loopingWidth.setAttribute('values', '12;18;12');
    loopingWidth.setAttribute('repeatCount', 'indefinite');
    looping.append(loopingWidth);
    const group = document.createElementNS(svgNs, 'g');
    const groupWidth = document.createElementNS(svgNs, 'animate');
    groupWidth.setAttribute('attributeName', 'width');
    groupWidth.setAttribute('fill', 'freeze');
    group.append(groupWidth);
    svg.append(track, halo, gauge, beam, dot, shift, looping, group);
    const widget = document.createElement('div');
    widget.setAttribute('data-widget-mounted', '');
    const header = document.createElement('div');
    const title = document.createElement('h4');
    title.className = 'MuiTypography-h4';
    title.textContent = 'Title';
    const edit = document.createElement('button');
    edit.textContent = 'Edit';
    header.append(title, edit);
    const metric = document.createElement('button');
    metric.textContent = '42';
    const handle = document.createElement('span');
    handle.className = 'react-resizable-handle';
    widget.append(header, metric, handle, svg);
    grid.replaceChildren(widget);

    const cloneExport = (source: Node, keep: (node: HTMLElement) => boolean, isRoot = false): Node | null => {
      if (!isRoot && source instanceof Element && !keep(source as unknown as HTMLElement)) return null;
      const clone = source.cloneNode(false);
      Array.from(source.childNodes).forEach((child) => {
        const clonedChild = cloneExport(child, keep);
        if (clonedChild) clone.appendChild(clonedChild);
      });
      return clone;
    };

    // Act
    await capture(grid, 'png');

    // Assert: live animations stay put, and the clone keeps final rect geometry without the entrance.
    const filter = vi.mocked(toBlob).mock.calls[0][1]!.filter!;
    expect(filter(entranceHeight as unknown as HTMLElement)).toBe(false);
    expect(filter(entranceY as unknown as HTMLElement)).toBe(false);
    expect(filter(entranceWidth as unknown as HTMLElement)).toBe(false);
    expect(entranceHeight.parentElement).toBe(halo);
    expect(entranceY.parentElement).toBe(halo);
    expect(entranceWidth.parentElement).toBe(gauge);
    expect(halo.getAttribute('y')).toBe('76');
    expect(halo.getAttribute('height')).toBe('80');
    expect(gauge.getAttribute('width')).toBe('40');
    expect(filter(track as unknown as HTMLElement)).toBe(true);
    expect(filter(halo as unknown as HTMLElement)).toBe(true);
    expect(filter(gauge as unknown as HTMLElement)).toBe(true);
    expect(filter(dash as unknown as HTMLElement)).toBe(true);
    expect(filter(pulse as unknown as HTMLElement)).toBe(true);
    expect(filter(fade as unknown as HTMLElement)).toBe(true);
    expect(filter(motion as unknown as HTMLElement)).toBe(true);
    expect(filter(entranceX as unknown as HTMLElement)).toBe(true);
    expect(filter(loopingWidth as unknown as HTMLElement)).toBe(true);
    expect(filter(groupWidth as unknown as HTMLElement)).toBe(true);
    expect(filter(svg as unknown as HTMLElement)).toBe(true);
    expect(filter(title)).toBe(true);
    expect(filter(edit)).toBe(false);
    expect(filter(metric)).toBe(true);
    expect(filter(handle)).toBe(false);

    const exported = cloneExport(grid, filter, true) as HTMLElement;
    const [exportedTrack, exportedHalo, exportedGauge, exportedShift, exportedLoop] = Array.from(exported.querySelectorAll('rect'));
    expect(exportedTrack.getAttribute('width')).toBe('3');
    expect(exportedTrack.getAttribute('height')).toBe('104');
    expect(exportedTrack.getAttribute('y')).toBe('52');
    expect(exportedHalo.getAttribute('x')).toBe('96.5');
    expect(exportedHalo.getAttribute('y')).toBe('76');
    expect(exportedHalo.getAttribute('width')).toBe('7');
    expect(exportedHalo.getAttribute('height')).toBe('80');
    expect(exportedHalo.querySelector('animate')).toBeNull();
    expect(exportedGauge.getAttribute('width')).toBe('40');
    expect(exportedGauge.getAttribute('height')).toBe('5');
    expect(exportedGauge.getAttribute('y')).toBe('188');
    expect(exportedGauge.querySelector('animate')).toBeNull();
    expect(exportedShift.querySelector('animate')?.getAttribute('attributeName')).toBe('x');
    expect(exportedLoop.querySelector('animate')?.getAttribute('repeatCount')).toBe('indefinite');
    expect(exported.querySelector('animate[attributeName="stroke-dashoffset"]')).not.toBeNull();
    expect(exported.querySelector('animate[attributeName="r"]')).not.toBeNull();
    expect(exported.querySelector('animate[attributeName="opacity"]')).not.toBeNull();
    expect(exported.querySelector('animateMotion')).not.toBeNull();
    expect(exported.querySelector('g > animate[attributeName="width"]')).not.toBeNull();
    expect(download).toHaveBeenCalledWith(png, 'Ops_East_West.png', 'image/png');
  });

  it.each([
    {
      label: 'extreme width',
      width: 16384,
      height: 500,
      expectedRatio: MAX_EXPORT_SIDE / 16384,
    },
    {
      label: 'extreme height',
      width: 500,
      height: 16384,
      expectedRatio: MAX_EXPORT_SIDE / 16384,
    },
  ])('bounds pixelRatio by side limit for $label while retaining full scroll dimensions', async ({ width, height, expectedRatio }) => {
    vi.stubGlobal('devicePixelRatio', 2);
    setScrollSize(grid, width, height);

    await capture(grid, 'png');

    const options = vi.mocked(toBlob).mock.calls[0][1]!;
    expect(options.width).toBe(width);
    expect(options.height).toBe(height);
    expect(options.pixelRatio).toBe(expectedRatio);
    expect(width * options.pixelRatio!).toBeLessThanOrEqual(MAX_EXPORT_SIDE);
    expect(height * options.pixelRatio!).toBeLessThanOrEqual(MAX_EXPORT_SIDE);
    expect((width * options.pixelRatio!) * (height * options.pixelRatio!)).toBeLessThanOrEqual(MAX_EXPORT_PIXELS);
  });

  it.each(['png', 'pdf'] as const)('offsets two scrolled virtual lists in the $format export and leaves live rows in place', async (format) => {
    // Arrange: two scrolled virtual lists, one at the top, a relative list that is not virtual, and a menu.
    const originalAppendChild = Node.prototype.appendChild;
    const first = mountVirtualList(180, [130, 180, 230], 'list-a');
    const second = mountVirtualList(40, [40, 90], 'list-b');
    const zero = mountVirtualList(0, [0, 50], 'list-zero');
    const plainScroller = document.createElement('div');
    plainScroller.style.overflow = 'auto';
    const plainWrites = trackScrollTop(plainScroller, 90);
    const plain = document.createElement('div');
    plain.id = 'plain-list';
    plain.setAttribute('role', 'list');
    plain.style.position = 'relative';
    const plainItem = document.createElement('div');
    plainItem.setAttribute('role', 'listitem');
    plainItem.textContent = 'Static row';
    plain.append(plainItem);
    plainScroller.append(plain);
    const menuScroller = document.createElement('div');
    menuScroller.style.overflow = 'auto';
    const menuWrites = trackScrollTop(menuScroller, 200);
    const menu = document.createElement('div');
    menu.id = 'menu-list';
    menu.setAttribute('role', 'list');
    const menuItem = document.createElement('div');
    menuItem.setAttribute('role', 'listitem');
    menuItem.textContent = 'Not virtual';
    menu.append(menuItem);
    menuScroller.append(menu);
    grid.append(first.scroller, second.scroller, zero.scroller, plainScroller, menuScroller);
    document.body.append(grid);
    const lists = [first, second, zero];
    const liveCss = lists.map(entry => ({
      list: entry.list.style.cssText,
      rows: entry.rows.map(row => row.style.cssText),
    }));
    const liveTops = lists.map(entry => ({
      list: getComputedStyle(entry.list).top,
      rows: entry.rows.map(row => getComputedStyle(row).top),
    }));

    try {
      vi.mocked(toBlob).mockImplementationOnce(async (node, options) => {
        expect(node).toBe(grid);
        const marked = Array.from(grid.querySelectorAll<HTMLElement>('*')).filter(el => exportMarker(el));
        expect(marked).toEqual([first.list, second.list]);
        const firstMarker = exportMarker(first.list);
        const secondMarker = exportMarker(second.list);
        expect(firstMarker).toBeTruthy();
        expect(secondMarker).toBeTruthy();
        expect(firstMarker).not.toBe(secondMarker);
        const style = grid.querySelector('style');
        expect(style?.parentElement).toBe(grid);
        expect(style?.textContent).toBe([
          `:root > foreignObject [${firstMarker}] { top: -180px !important; }`,
          `:root > foreignObject [${secondMarker}] { top: -40px !important; }`,
        ].join('\n'));
        expect(options?.filter?.(style as HTMLElement)).toBe(true);
        // A static list has no computed top. The scrolled menu must not receive its scroll offset.
        expect(standaloneListExport(grid)).toEqual({
          a: '-180px',
          b: '-40px',
          zero: '0px',
          plain: '0px',
          menu: '',
          inlineTop: '0px',
          rowTransform: 'translateY(130px)',
        });
        lists.forEach((entry, index) => {
          expect(entry.list.style.cssText).toBe(liveCss[index].list);
          expect(entry.rows.map(row => row.style.cssText)).toEqual(liveCss[index].rows);
          expect(getComputedStyle(entry.list).top).toBe(liveTops[index].list);
          expect(entry.rows.map(row => getComputedStyle(row).top)).toEqual(liveTops[index].rows);
          expect(entry.scrollerWrites).toEqual([]);
          expect(entry.listWrites).toEqual([]);
        });
        expect(plainWrites).toEqual([]);
        expect(menuWrites).toEqual([]);
        expect(plain.style.top).toBe('');
        expect(menu.style.top).toBe('');
        expect(Node.prototype.appendChild).toBe(originalAppendChild);
        return png;
      });

      // Act
      await capture(grid, format);

      // Assert
      expect(Array.from(grid.querySelectorAll<HTMLElement>('*')).filter(el => exportMarker(el))).toEqual([]);
      expect(grid.querySelector('style')).toBeNull();
      lists.forEach((entry, index) => {
        expect(entry.list.style.cssText).toBe(liveCss[index].list);
        expect(entry.rows.map(row => row.style.cssText)).toEqual(liveCss[index].rows);
        expect(getComputedStyle(entry.list).top).toBe(liveTops[index].list);
        expect(entry.rows.map(row => getComputedStyle(row).top)).toEqual(liveTops[index].rows);
        expect(entry.scroller.scrollTop).toBe([180, 40, 0][index]);
        expect(entry.scrollerWrites).toEqual([]);
        expect(entry.listWrites).toEqual([]);
      });
      expect(plainWrites).toEqual([]);
      expect(menuWrites).toEqual([]);
      expect(plainScroller.scrollTop).toBe(90);
      expect(menuScroller.scrollTop).toBe(200);
      expect(Node.prototype.appendChild).toBe(originalAppendChild);
      expect(vi.getTimerCount()).toBe(0);
      expect(grid.hasAttribute('xmlns:data')).toBe(false);
      expect(download).toHaveBeenCalledWith(
        expect.any(Blob),
        `Ops_East_West.${format}`,
        format === 'pdf' ? 'application/pdf' : 'image/png',
      );
    } finally {
      grid.remove();
    }
  });

  it('clears virtual list export markers and style when capture fails', async () => {
    // Arrange
    const originalAppendChild = Node.prototype.appendChild;
    const first = mountVirtualList(180, [180, 230], 'list-a');
    const second = mountVirtualList(40, [40], 'list-b');
    const zero = mountVirtualList(0, [0], 'list-zero');
    first.list.setAttribute('data-export-virtual-list-0', 'kept');
    zero.list.setAttribute('data-export-virtual-list-9', 'other');
    const kept = document.createElement('style');
    kept.textContent = '.kept { color: red; }';
    grid.append(kept, first.scroller, second.scroller, zero.scroller);
    document.body.append(grid);
    const lists = [first, second, zero];
    const liveCss = lists.map(entry => ({
      list: entry.list.style.cssText,
      rows: entry.rows.map(row => row.style.cssText),
    }));
    const liveTops = lists.map(entry => getComputedStyle(entry.list).top);
    const liveRowTops = lists.map(entry => entry.rows.map(row => getComputedStyle(row).top));
    let sawExportStyle = false;

    try {
      vi.mocked(toBlob).mockImplementationOnce(async () => {
        expect(first.list.getAttribute('data-export-virtual-list-0')).toBe('');
        expect(exportMarker(second.list)).toBe('data-export-virtual-list-1');
        expect(zero.list.getAttribute('data-export-virtual-list-9')).toBe('other');
        expect(zero.list.hasAttribute('data-export-virtual-list-0')).toBe(false);
        expect(zero.list.hasAttribute('data-export-virtual-list-1')).toBe(false);
        expect(first.rows.every(row => exportMarker(row) === null)).toBe(true);
        expect(exportMarker(first.scroller)).toBeNull();
        const styles = Array.from(grid.querySelectorAll('style'));
        const exported = styles.find(style => style.textContent?.includes(':root > foreignObject'));
        sawExportStyle = exported != null;
        expect(exported?.textContent).toBe([
          ':root > foreignObject [data-export-virtual-list-0] { top: -180px !important; }',
          ':root > foreignObject [data-export-virtual-list-1] { top: -40px !important; }',
        ].join('\n'));
        expect(styles).toContain(kept);
        lists.forEach((entry, index) => {
          expect(entry.list.style.cssText).toBe(liveCss[index].list);
          expect(entry.rows.map(row => row.style.cssText)).toEqual(liveCss[index].rows);
          expect(getComputedStyle(entry.list).top).toBe(liveTops[index]);
          expect(entry.rows.map(row => getComputedStyle(row).top)).toEqual(liveRowTops[index]);
          expect(entry.scrollerWrites).toEqual([]);
          expect(entry.listWrites).toEqual([]);
        });
        expect(Node.prototype.appendChild).toBe(originalAppendChild);
        throw new Error('failed');
      });

      // Act
      await expect(capture(grid, 'png')).rejects.toThrow('failed');

      // Assert
      expect(sawExportStyle).toBe(true);
      expect(first.list.getAttribute('data-export-virtual-list-0')).toBe('kept');
      expect(exportMarker(second.list)).toBeNull();
      expect(second.list.getAttributeNames().some(name => name.startsWith(LIST_EXPORT_PREFIX))).toBe(false);
      expect(zero.list.getAttribute('data-export-virtual-list-9')).toBe('other');
      expect(zero.list.hasAttribute('data-export-virtual-list-0')).toBe(false);
      expect(Array.from(grid.querySelectorAll('style'))).toEqual([kept]);
      lists.forEach((entry, index) => {
        expect(entry.list.style.cssText).toBe(liveCss[index].list);
        expect(entry.rows.map(row => row.style.cssText)).toEqual(liveCss[index].rows);
        expect(getComputedStyle(entry.list).top).toBe(liveTops[index]);
        expect(entry.rows.map(row => getComputedStyle(row).top)).toEqual(liveRowTops[index]);
        expect(entry.scroller.scrollTop).toBe([180, 40, 0][index]);
        expect(entry.scrollerWrites).toEqual([]);
        expect(entry.listWrites).toEqual([]);
      });
      expect(Node.prototype.appendChild).toBe(originalAppendChild);
      expect(vi.getTimerCount()).toBe(0);
      expect(grid.hasAttribute('xmlns:data')).toBe(false);
      expect(download).not.toHaveBeenCalled();
    } finally {
      grid.remove();
    }
  });
});
