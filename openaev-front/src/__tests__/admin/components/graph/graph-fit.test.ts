import { describe, expect, it } from 'vitest';

import {
  canvasClearance,
  clearedPadding,
  cornerCardSide,
  FIT_CLEARANCE_MARGIN,
  type FitPadding,
  NO_CLEARANCE,
} from '../../../../admin/components/graph/graph-fit';

const PAGE_BASE: FitPadding = {
  top: '80px',
  right: '10%',
  bottom: '10%',
  left: '10%',
};

describe('clearedPadding', () => {
  it('keeps the base padding when nothing hides the canvas', () => {
    expect(clearedPadding(0.15, NO_CLEARANCE)).toBe(0.15);
    expect(clearedPadding(PAGE_BASE, NO_CLEARANCE)).toBe(PAGE_BASE);
  });

  it('keeps the graph clear of a hidden side, the other sides unchanged', () => {
    expect(clearedPadding(PAGE_BASE, {
      ...NO_CLEARANCE,
      right: 288,
    })).toEqual({
      ...PAGE_BASE,
      right: `${288 + FIT_CLEARANCE_MARGIN}px`,
    });
  });

  it('turns a fractional base into percentages on the sides it keeps', () => {
    expect(clearedPadding(0.15, {
      ...NO_CLEARANCE,
      left: 100,
    })).toEqual({
      top: '15%',
      right: '15%',
      bottom: '15%',
      left: `${100 + FIT_CLEARANCE_MARGIN}px`,
    });
  });
});

describe('cornerCardSide', () => {
  it('clears a tall narrow legend on the left and a wide short one at the bottom', () => {
    const canvas = {
      width: 1178,
      height: 700,
    };
    expect(cornerCardSide({
      width: 150,
      height: 300,
    }, canvas)).toBe('left');
    expect(cornerCardSide({
      width: 600,
      height: 40,
    }, canvas)).toBe('bottom');
  });

  it('clears nothing for a card not drawn', () => {
    expect(cornerCardSide({
      width: 0,
      height: 0,
    }, {
      width: 1000,
      height: 600,
    })).toBeNull();
  });
});

describe('canvasClearance', () => {
  it('keeps the graph out of the part of the card past the window (1080 px, shell min width 1400)', () => {
    // UX round 1 A1 of #10302: the card spans x 201 to 1379 in a 1080 px window.
    const clearance = canvasClearance({
      left: 201,
      right: 1379,
      width: 1178,
      height: 700,
      viewportWidth: 1080,
      legendWidth: 0,
      legendHeight: 0,
    }, []);
    expect(clearance.right).toBe(1379 - 1080);
    expect(clearance.left).toBe(0);
  });

  it('keeps the graph left of the Start here panel, the wider of the right panels winning', () => {
    const clearance = canvasClearance({
      left: 201,
      right: 1700,
      width: 1499,
      height: 700,
      viewportWidth: 1728,
      legendWidth: 0,
      legendHeight: 0,
    }, [0, 288]);
    expect(clearance.right).toBe(288);
  });

  it('counts the panels over the part past the window once, never added up', () => {
    const clearance = canvasClearance({
      left: 201,
      right: 1379,
      width: 1178,
      height: 700,
      viewportWidth: 1080,
      legendWidth: 0,
      legendHeight: 0,
    }, [288]);
    expect(clearance.right).toBe(299);
  });

  it('keeps the legend clear on its cheaper side', () => {
    const clearance = canvasClearance({
      left: 201,
      right: 1700,
      width: 1499,
      height: 700,
      viewportWidth: 1728,
      legendWidth: 162,
      legendHeight: 312,
    }, []);
    expect(clearance.left).toBe(162);
    expect(clearance.bottom).toBe(0);
  });

  it('falls back to the panels alone before the canvas is measured', () => {
    expect(canvasClearance(null, [364, 0])).toEqual({
      ...NO_CLEARANCE,
      right: 364,
    });
  });
});
