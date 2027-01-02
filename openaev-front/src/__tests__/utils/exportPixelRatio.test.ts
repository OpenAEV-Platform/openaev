import { afterEach, describe, expect, it, vi } from 'vitest';

import { exportPixelRatio, MAX_EXPORT_PIXELS, MAX_EXPORT_SIDE } from '../../utils/exportPixelRatio';

describe('exportPixelRatio', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('uses devicePixelRatio capped at 2 for normal dimensions', () => {
    vi.stubGlobal('devicePixelRatio', 1);
    expect(exportPixelRatio(800, 1200)).toBe(1);

    vi.stubGlobal('devicePixelRatio', 2);
    expect(exportPixelRatio(800, 1200)).toBe(2);

    vi.stubGlobal('devicePixelRatio', 3);
    expect(exportPixelRatio(800, 1200)).toBe(2);
  });

  it('bounds pixelRatio by pixel area for 4000x5000 at DPR 2', () => {
    vi.stubGlobal('devicePixelRatio', 2);
    const ratio = exportPixelRatio(4000, 5000);
    expect(ratio).toBeCloseTo(Math.sqrt(MAX_EXPORT_PIXELS / (4000 * 5000)), 10);
    expect(4000 * ratio).toBeLessThanOrEqual(MAX_EXPORT_SIDE);
    expect(5000 * ratio).toBeLessThanOrEqual(MAX_EXPORT_SIDE);
  });

  it('bounds pixelRatio by side limit for extreme width or height', () => {
    vi.stubGlobal('devicePixelRatio', 2);

    const wideRatio = exportPixelRatio(16384, 500);
    expect(wideRatio).toBe(MAX_EXPORT_SIDE / 16384);
    expect(16384 * wideRatio).toBe(MAX_EXPORT_SIDE);

    const tallRatio = exportPixelRatio(500, 16384);
    expect(tallRatio).toBe(MAX_EXPORT_SIDE / 16384);
    expect(16384 * tallRatio).toBe(MAX_EXPORT_SIDE);
  });

  it('falls back to the base pixel ratio for non-positive dimensions', () => {
    vi.stubGlobal('devicePixelRatio', 2);
    expect(exportPixelRatio(0, 0)).toBe(2);
    expect(exportPixelRatio(-100, 500)).toBe(2);
  });
});
