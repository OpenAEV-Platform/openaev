import { useEffect, useState } from 'react';

import { fetchMyUnreadNewsFeedCount, type NewsFeedCategory } from '../../../actions/news_feed/news-feed-actions';
import { MESSAGING$ } from '../../../utils/Environment';
import { subscribeStreamEvent } from '../../../utils/hooks/useDataLoader';
import { useIsFeatureEnabled } from '../../../utils/utils';
import { NEWS_FEED_STREAM_BATCH_MS, parseNewsFeedItemStreamEvent } from './newsFeedStream';

/**
 * Number of unread news feed items of the current user, only those of `category` when there is one (the top bar
 * counts them all, a tab its own category), 0 when the tenant is not registered on XTM Hub.
 * It is loaded on mount, then refreshed from the server on each news feed item stream event (items reach
 * the user whatever tenant they browse, so the stream alone cannot tell whether they show here), when the
 * news feed page marked the items read, and when the stream reconnects, since the events missed meanwhile
 * are not replayed. A failed refresh keeps the last known count.
 * A tab whose type XTM Hub does not provision is hidden, so it passes `available` as false: nothing is fetched
 * and the count is 0.
 */
const useNewsFeedUnreadCount = (category?: NewsFeedCategory, available = true): number => {
  const enabled = useIsFeatureEnabled('XTM_HUB_NEWS_FEED') && available;
  const [count, setCount] = useState(0);

  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    let active = true;
    let latestRequest = 0;
    let refreshTimer: ReturnType<typeof setTimeout> | undefined;
    let lastRefreshAt = 0;
    const refresh = () => {
      lastRefreshAt = Date.now();
      // Only the latest answer counts: an older request may resolve after a newer one.
      const requestId = ++latestRequest;
      fetchMyUnreadNewsFeedCount(false, category)
        .then(({ data }) => {
          if (active && requestId === latestRequest) {
            setCount(data ?? 0);
          }
        })
        .catch(() => {});
    };
    refresh();

    const unsubscribe = subscribeStreamEvent('message', (event: MessageEvent) => {
      if (parseNewsFeedItemStreamEvent(event) === null || refreshTimer !== undefined) {
        return;
      }
      refreshTimer = setTimeout(() => {
        refreshTimer = undefined;
        refresh();
      }, NEWS_FEED_STREAM_BATCH_MS);
    });
    // The first connection opens right after the fetch of the mount, which is fresh enough: only a later
    // open is a reconnection, after which the count may have missed events.
    const unsubscribeOpen = subscribeStreamEvent('open', () => {
      if (Date.now() - lastRefreshAt >= NEWS_FEED_STREAM_BATCH_MS) {
        refresh();
      }
    });
    const subscription = MESSAGING$.refreshNewsFeedUnreadCount.subscribe(refresh);

    return () => {
      active = false;
      unsubscribe();
      unsubscribeOpen();
      subscription.unsubscribe();
      clearTimeout(refreshTimer);
    };
  }, [enabled, category]);

  return enabled ? count : 0;
};

export default useNewsFeedUnreadCount;
