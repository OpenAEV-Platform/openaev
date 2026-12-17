import { useMatch } from 'react-router';

import { REPORTING_RENDER_ROUTE } from '../../../constants/BaseUrls';
import { type PlatformSettings } from '../../../utils/api-types';
import LicenseBanner from '../trialbanners/LicenseBanner';
import NewsFeedRegisterBanner from '../trialbanners/NewsFeedRegisterBanner';
import StartTrialBanner from '../trialbanners/StartTrialBanner';
import SystemBanners from './SystemBanners';

interface Props { settings: PlatformSettings }

/** Banners displayed at the very top of the platform, except on the standalone report render route (chrome-less). */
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
