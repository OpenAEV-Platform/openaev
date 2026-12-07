import { type FunctionComponent } from 'react';

import MarketplaceHero from '../../../../components/common/marketplace/page/MarketplaceHero';
import { useFormatter } from '../../../../components/i18n';

// Same header as the Scenarios and Threat Arsenal pages, without stats: the findings have a single
// location, so a counter would only repeat the number of results of the toolbar.
const FindingHero: FunctionComponent = () => {
  const { t } = useFormatter();

  return (
    <MarketplaceHero
      title={t('Findings')}
      subtitle={t('Browse what your simulations detected on your assets.')}
    />
  );
};

export default FindingHero;
