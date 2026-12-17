import { type SearchPaginationInput } from '../../../../utils/api-types';
import useSearchTotal from '../../../../utils/hooks/useSearchTotal';
import { type MarketplaceHeroStat } from './MarketplaceHero';

// A hero tile counting what a catalogue search finds.
const useCatalogStat = (
  search: (input: SearchPaginationInput) => Promise<{ data: { totalElements?: number } }>,
  stat: Omit<MarketplaceHeroStat, 'value'>,
): MarketplaceHeroStat[] => {
  const total = useSearchTotal(search);
  return [{
    ...stat,
    value: total ?? 0,
  }];
};

export default useCatalogStat;
