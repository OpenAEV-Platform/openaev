import { type FunctionComponent } from 'react';

import { useFormatter } from '../../../i18n';
import MarketplaceTabs from './MarketplaceTabs';

interface Props {
  active: 'active' | 'available';
  // The Active tab's route; the Available tab lives under it.
  baseUrl: string;
}

// The Available tab lists the catalogue.
const MarketplaceCatalogTabs: FunctionComponent<Props> = ({ active, baseUrl }) => {
  const { t } = useFormatter();
  return (
    <MarketplaceTabs
      active={active}
      tabs={[
        {
          value: 'active',
          label: t('Active'),
          to: baseUrl,
        },
        {
          value: 'available',
          label: t('Available'),
          to: `${baseUrl}/available`,
        },
      ]}
    />
  );
};

export default MarketplaceCatalogTabs;
