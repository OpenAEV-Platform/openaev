import '@testing-library/jest-dom/vitest';

import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import PlatformBanners from '../../../public/components/systembanners/PlatformBanners';
import { type PlatformSettings } from '../../../utils/api-types';

vi.mock('../../../public/components/systembanners/SystemBanners', () => ({ default: () => <div data-testid="system-banners" /> }));
vi.mock('../../../public/components/trialbanners/NewsFeedRegisterBanner', () => ({ default: () => <div data-testid="news-feed-register-banner" /> }));
vi.mock('../../../public/components/trialbanners/LicenseBanner', () => ({ default: () => <div data-testid="license-banner" /> }));
vi.mock('../../../public/components/trialbanners/StartTrialBanner', () => ({ default: () => <div data-testid="start-trial-banner" /> }));

const BANNER_TEST_IDS = ['system-banners', 'news-feed-register-banner', 'license-banner', 'start-trial-banner'];

const renderBanners = (path: string, basename?: string) => render(
  <MemoryRouter initialEntries={[path]} basename={basename}>
    <PlatformBanners settings={{} as PlatformSettings} />
  </MemoryRouter>,
);

describe('PlatformBanners', () => {
  afterEach(() => {
    cleanup();
  });

  it('given an admin page should display every top banner', () => {
    renderBanners('/admin/reporting');

    BANNER_TEST_IDS.forEach(testId => expect(screen.getByTestId(testId)).toBeInTheDocument());
  });

  it('given the standalone report render route should display no top banner', () => {
    renderBanners('/reporting/report-1/render');

    BANNER_TEST_IDS.forEach(testId => expect(screen.queryByTestId(testId)).not.toBeInTheDocument());
  });

  it('given the standalone report render route under a tenant basename should display no top banner', () => {
    renderBanners('/tenant-1/reporting/report-1/render', '/tenant-1');

    BANNER_TEST_IDS.forEach(testId => expect(screen.queryByTestId(testId)).not.toBeInTheDocument());
  });

  it('given an admin route ending in /render should still display the top banners', () => {
    renderBanners('/admin/reporting/report-1/render');

    BANNER_TEST_IDS.forEach(testId => expect(screen.getByTestId(testId)).toBeInTheDocument());
  });
});
