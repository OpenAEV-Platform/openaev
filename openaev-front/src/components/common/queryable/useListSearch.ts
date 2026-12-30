import { useRef, useState } from 'react';

import { type SearchPaginationInput } from '../../../utils/api-types';
import { type Page } from './Page';

/**
 * Tells a paginated list whether its rows are loading, failed to load, or are
 * loaded, so an empty list is never shown for a search that failed. Spread
 * `paginationProps` on PaginationComponentV2.
 */
const useListSearch = <T extends object>(search: (input: SearchPaginationInput) => Promise<{ data: Page<T> }>) => {
  const [loading, setLoading] = useState<boolean>(true);
  const [failed, setFailed] = useState<boolean>(false);
  const [reloadContentCount, setReloadContentCount] = useState<number>(0);
  // Only the latest search may report a failure: a superseded one is ignored.
  const latestSearch = useRef<number>(0);

  const fetch = (input: SearchPaginationInput) => {
    latestSearch.current += 1;
    const currentSearch = latestSearch.current;
    setFailed(false);
    return search(input).catch((error: unknown) => {
      if (currentSearch === latestSearch.current) {
        setFailed(true);
      }
      throw error;
    });
  };

  return {
    loading,
    failed,
    retry: () => setReloadContentCount(count => count + 1),
    paginationProps: {
      fetch,
      setLoading,
      reloadContentCount,
      // The total belongs to the last search that succeeded: hidden while the list failed to load.
      disablePagination: failed,
    },
  };
};

export default useListSearch;
