// Browsers refuse canvases beyond ~16k on a side or ~2^28 pixels, and answer with a blank image
// rather than an error: a huge export is captured at a lower density instead.
export const MAX_EXPORT_SIDE = 8192;
export const MAX_EXPORT_PIXELS = 32_000_000;

export const exportPixelRatio = (width: number, height: number) => {
  const baseRatio = Math.min(2, window.devicePixelRatio || 1);
  if (!(width > 0 && height > 0)) {
    return baseRatio;
  }
  return Math.min(
    baseRatio,
    MAX_EXPORT_SIDE / width,
    MAX_EXPORT_SIDE / height,
    Math.sqrt(MAX_EXPORT_PIXELS / (width * height)),
  );
};
