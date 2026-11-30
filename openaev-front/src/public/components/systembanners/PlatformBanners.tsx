import { useMatch } from 'react-router';

import { type PlatformSettings } from '../../../utils/api-types';
import LicenseBanner from '../trialbanners/LicenseBanner';
import NewsFeedRegisterBanner from '../trialbanners/NewsFeedRegisterBanner';
import StartTrialBanner from '../trialbanners/StartTrialBanner';
import SystemBanners from './SystemBanners';

/**
 * Standalone (chrome-less) report render route, relative to the router basename. It is embedded as the
 * in-app report preview and captured headless for the PDF, so it must not show the platform banners.
 */
export const REPORTING_RENDER_ROUTE = 'reporting/:reportingId/render';

interface Props { settings: PlatformSettings }

/** Banners displayed at the very top of the platform, except on the chrome-less routes. */
const PlatformBanners = ({ settings }: Props) => {
  const isReportingRender = useMatch(REPORTING_RENDER_ROUTE) !== null;
  if (isReportingRender) {
    return null;
  }
  return (
    <>
      <SystemBanners settings={settings} />
      <NewsFeedRegisterBanner />
      <LicenseBanner settings={settings} />
      <StartTrialBanner settings={settings} />
    </>
  );
};

export default PlatformBanners;
