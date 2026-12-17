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
});
