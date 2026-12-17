import { useEffect, useState } from 'react';

import { fetchFindingFacetCounts } from '../../../actions/findings/finding-actions';
import { type FindingFacetCountsOutput, type SearchPaginationInput } from '../../../utils/api-types';

// Finding counts per type under the current filters; null until the first answer, or when it fails.
const useFindingFacetCounts = (searchPaginationInput: SearchPaginationInput): FindingFacetCountsOutput | null => {
  const [counts, setCounts] = useState<FindingFacetCountsOutput | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchFindingFacetCounts(searchPaginationInput)
      .then((response) => {
        if (!cancelled) setCounts(response.data ?? null);
      })
      .catch(() => {
        if (!cancelled) setCounts(null);
      });
    return () => {
      cancelled = true;
    };
  }, [searchPaginationInput]);

  return counts;
};

export default useFindingFacetCounts;
