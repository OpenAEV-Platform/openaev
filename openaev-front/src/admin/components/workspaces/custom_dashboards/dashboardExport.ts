import { toJpeg, toPng } from 'html-to-image';

export type DashboardExportFormat = 'png' | 'pdf';

const PIXEL_RATIO = 2;
// A PDF page tops out at 14400 units: bigger dashboards are scaled down to fit.
const PDF_MAX_UNITS = 14400;

const download = (blob: Blob, filename: string) => {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.download = filename;
  a.href = url;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
};

const dataUrlToBytes = (dataUrl: string) => {
  const binary = atob(dataUrl.split(',')[1]);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
  return bytes;
};

/** One-page PDF embedding a JPEG: no library needed for a picture of the dashboard. */
export const jpegToPdf = (jpeg: Uint8Array, pixelWidth: number, pixelHeight: number): Blob => {
  const scale = Math.min(0.75, PDF_MAX_UNITS / Math.max(pixelWidth, pixelHeight));
  const width = Math.round(pixelWidth * scale);
  const height = Math.round(pixelHeight * scale);
  const encoder = new TextEncoder();
  const chunks: Uint8Array[] = [];
  const offsets: number[] = [];
  let length = 0;
  const push = (data: Uint8Array | string) => {
    const bytes = typeof data === 'string' ? encoder.encode(data) : data;
    chunks.push(bytes);
    length += bytes.length;
  };
  const startObject = (id: number) => {
    offsets[id] = length;
    push(`${id} 0 obj\n`);
  };
  const content = `q ${width} 0 0 ${height} 0 0 cm /Im0 Do Q`;

  push('%PDF-1.4\n');
  startObject(1);
  push('<< /Type /Catalog /Pages 2 0 R >>\nendobj\n');
  startObject(2);
  push('<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n');
  startObject(3);
  push(`<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${width} ${height}] /Resources << /XObject << /Im0 4 0 R >> >> /Contents 5 0 R >>\nendobj\n`);
  startObject(4);
  push(`<< /Type /XObject /Subtype /Image /Width ${pixelWidth} /Height ${pixelHeight} /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.length} >>\nstream\n`);
  push(jpeg);
  push('\nendstream\nendobj\n');
  startObject(5);
  push(`<< /Length ${content.length} >>\nstream\n${content}\nendstream\nendobj\n`);
  const xref = length;
  push('xref\n0 6\n0000000000 65535 f \n');
  for (let id = 1; id <= 5; id += 1) push(`${String(offsets[id]).padStart(10, '0')} 00000 n \n`);
  push(`trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF`);
  return new Blob(chunks as BlobPart[], { type: 'application/pdf' });
};

/** Elements marked `data-export-ignore` (toolbars, menus) are left out of the picture. */
const IGNORED_CLASSES = ['MuiDialog-root', 'MuiDrawer-docked', 'MuiPopover-root'];
const filter = (node: HTMLElement) => {
  if (!(node instanceof HTMLElement)) return true;
  if (node.dataset?.exportIgnore !== undefined) return false;
  const className = node.className?.toString() ?? '';
  return !IGNORED_CLASSES.some(ignored => className.includes(ignored));
};

export const exportDashboard = async (
  element: HTMLElement,
  format: DashboardExportFormat,
  filename: string,
  backgroundColor: string | undefined,
) => {
  const options = {
    backgroundColor,
    pixelRatio: PIXEL_RATIO,
    skipFonts: true,
    style: { margin: '0' },
    imagePlaceholder: '',
    filter,
    // A broken image must not abort the export: its area stays empty.
    onImageErrorHandler: () => {},
  };
  if (format === 'png') {
    const png = await toPng(element, options);
    download(new Blob([dataUrlToBytes(png) as BlobPart], { type: 'image/png' }), `${filename}.png`);
    return;
  }
  const jpeg = await toJpeg(element, {
    ...options,
    quality: 0.92,
  });
  download(jpegToPdf(dataUrlToBytes(jpeg), element.offsetWidth * PIXEL_RATIO, element.offsetHeight * PIXEL_RATIO), `${filename}.pdf`);
};
