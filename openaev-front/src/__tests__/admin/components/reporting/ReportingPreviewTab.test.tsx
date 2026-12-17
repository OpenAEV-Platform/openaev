import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { cleanup, render, screen } from '@testing-library/react';
import { generatePath, matchPath } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import ReportingPreviewTab from '../../../../admin/components/reporting/ReportingPreviewTab';
import { REPORTING_RENDER_ROUTE } from '../../../../constants/BaseUrls';
import { computeTenantBasename } from '../../../../utils/url-helper';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));
vi.mock('../../../../utils/url-helper', () => ({ computeTenantBasename: vi.fn() }));

const REPORTING_ID = 'report-1';

const renderPreview = (basename: string) => {
  vi.mocked(computeTenantBasename).mockReturnValue(basename);
  render(
    <TooltipProvider>
      <ReportingPreviewTab reportingId={REPORTING_ID} />
    </TooltipProvider>,
  );
  return screen.getByTitle('Report preview');
};

describe('ReportingPreviewTab', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('given a tenant basename should point the iframe to the render route under it', () => {
    const iframe = renderPreview('/app/tenant-1');

    expect(iframe).toHaveAttribute('src', '/app/tenant-1/reporting/report-1/render');
  });

  it('given an empty basename should point the iframe to the render route at the root', () => {
    const iframe = renderPreview('');

    expect(iframe).toHaveAttribute('src', '/reporting/report-1/render');
  });

  it('given a basename should build a url matching the render route without a double slash', () => {
    const src = renderPreview('/app/tenant-1').getAttribute('src') as string;

    expect(src).not.toContain('//');
    expect(matchPath(`/${REPORTING_RENDER_ROUTE}`, src.replace('/app/tenant-1', ''))?.params).toEqual({ reportingId: REPORTING_ID });
    expect(src).toBe(`/app/tenant-1/${generatePath(REPORTING_RENDER_ROUTE, { reportingId: REPORTING_ID })}`);
  });
});
