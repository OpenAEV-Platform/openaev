/**
 * The framing of the page and embedded graph: the fit keeps every node in the part of the canvas the
 * user sees, never under a panel floating over it (Start here, the legend, the detail panel) nor past
 * the window's edge (the app shell keeps a minimum width, so on a narrow window the canvas card runs
 * past the right edge of the screen and a fit centred on the whole card lands off screen).
 */

export type FitSide = `${number}px` | `${number}%`;

export interface FitPadding {
  top: FitSide;
  right: FitSide;
  bottom: FitSide;
  left: FitSide;
}

/** Pixels hidden on each side of the canvas: a panel floating over it, or the part past the window. */
export interface FitClearance {
  top: number;
  right: number;
  bottom: number;
  left: number;
}

export const NO_CLEARANCE: FitClearance = {
  top: 0,
  right: 0,
  bottom: 0,
  left: 0,
};

/** The space kept between the graph and whatever hides a side of the canvas. */
export const FIT_CLEARANCE_MARGIN = 24;

const SIDES = ['top', 'right', 'bottom', 'left'] as const;

/**
 * The fit padding once the hidden sides are cleared: a side with a clearance keeps the graph that many
 * pixels (plus the margin) away from its edge; the other sides keep the base padding. A base given as a
 * fraction (React Flow's numeric padding) is returned as is when nothing is hidden.
 */
export const clearedPadding = (base: number | FitPadding, clearance: FitClearance): number | FitPadding => {
  if (SIDES.every(side => clearance[side] <= 0)) {
    return base;
  }
  const fraction = (value: number): FitSide => `${Math.round(value * 100)}%`;
  const sides: FitPadding = typeof base === 'number'
    ? {
        top: fraction(base),
        right: fraction(base),
        bottom: fraction(base),
        left: fraction(base),
      }
    : base;
  const side = (name: typeof SIDES[number]): FitSide => (clearance[name] > 0
    ? `${Math.ceil(clearance[name] + FIT_CLEARANCE_MARGIN)}px`
    : sides[name]);
  return {
    top: side('top'),
    right: side('right'),
    bottom: side('bottom'),
    left: side('left'),
  };
};

/**
 * The side a floating card anchored in a corner (the legend, bottom left) is cleared on: the one that
 * costs the canvas the smaller share of its room. Null for a card not drawn.
 */
export const cornerCardSide = (
  card: {
    width: number;
    height: number;
  },
  canvas: {
    width: number;
    height: number;
  },
): 'left' | 'bottom' | null => {
  if (card.width <= 0 || card.height <= 0 || canvas.width <= 0 || canvas.height <= 0) {
    return null;
  }
  return card.width / canvas.width <= card.height / canvas.height ? 'left' : 'bottom';
};

/** A padding side in pixels on a canvas side of the given length. */
const sidePixels = (value: FitSide, length: number): number => (value.endsWith('%')
  ? (parseFloat(value) / 100) * length
  : parseFloat(value));

/**
 * The zoom at which the whole graph fills the room the padding leaves on the canvas: the largest zoom
 * at which every node is in view. Null when nothing is measured yet.
 */
export const fittingZoom = (
  bounds: {
    width: number;
    height: number;
  },
  canvas: {
    width: number;
    height: number;
  },
  padding: number | FitPadding,
): number | null => {
  if (canvas.width <= 0 || canvas.height <= 0) {
    return null;
  }
  const sides: FitPadding = typeof padding === 'number'
    ? {
        top: `${padding * 100}%`,
        right: `${padding * 100}%`,
        bottom: `${padding * 100}%`,
        left: `${padding * 100}%`,
      }
    : padding;
  const width = canvas.width - sidePixels(sides.left, canvas.width) - sidePixels(sides.right, canvas.width);
  const height = canvas.height - sidePixels(sides.top, canvas.height) - sidePixels(sides.bottom, canvas.height);
  if (width <= 0 || height <= 0) {
    return null;
  }
  return Math.min(width / Math.max(bounds.width, 1), height / Math.max(bounds.height, 1));
};

/**
 * The lowest zoom a fit may use: the host's floor (the landing story keeps its labels legible) when
 * the whole graph fits above it, else the zoom that fits it, so no node is ever left out of view.
 */
export const fitFloor = (floor: number | undefined, fitting: number | null): number | undefined => {
  if (floor === undefined || fitting === null || fitting >= floor) {
    return floor;
  }
  return Math.max(0.1, fitting);
};

export interface CanvasGeometry {
  /** The canvas card's bounding box in the window. */
  left: number;
  right: number;
  width: number;
  height: number;
  /** The window's width, its scrollbar left out (document.documentElement.clientWidth). */
  viewportWidth: number;
  /** The legend card floating bottom left, 0 when not drawn. */
  legendWidth: number;
  legendHeight: number;
}

/**
 * What the fit keeps clear on each side of the canvas: the part past the window, the panels floating
 * over its right (anchored at the card's right edge, so they overlap the part past the window: the
 * wider of them wins, they never add up), and the legend on its cheaper side.
 */
export const canvasClearance = (geometry: CanvasGeometry | null, rightPanels: number[]): FitClearance => {
  const right = Math.max(0, ...rightPanels);
  if (!geometry) {
    return {
      ...NO_CLEARANCE,
      right,
    };
  }
  const legend = cornerCardSide(
    {
      width: geometry.legendWidth,
      height: geometry.legendHeight,
    },
    geometry,
  );
  return {
    top: 0,
    right: Math.max(right, Math.ceil(geometry.right - geometry.viewportWidth)),
    bottom: legend === 'bottom' ? geometry.legendHeight : 0,
    left: Math.max(legend === 'left' ? geometry.legendWidth : 0, Math.ceil(-geometry.left)),
  };
};
