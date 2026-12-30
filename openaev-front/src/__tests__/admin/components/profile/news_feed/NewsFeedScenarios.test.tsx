import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';

import { type NewsFeedItemOutput, type PlatformSettings, type User } from '../../../../../utils/api-types';
import { UserContext } from '../../../../../utils/hooks/useAuth';

const mocks = vi.hoisted(() => ({
  searchMyNewsFeedItems: vi.fn(),
  markAllMyNewsFeedItemsRead: vi.fn(),
  streamHandlers: new Map<string, (event: MessageEvent) => void>(),
}));

vi.mock('../../../../../actions/news_feed/news-feed-actions', () => ({
  searchMyNewsFeedItems: mocks.searchMyNewsFeedItems,
  markAllMyNewsFeedItemsRead: mocks.markAllMyNewsFeedItemsRead,
}));
// The tests resolve the empty, legacy Empty.jsx before Empty.tsx, as in the other news feed tests
vi.mock('../../../../../components/Empty', () => ({ default: ({ message }: { message: string }) => <p>{message}</p> }));
vi.mock('../../../../../utils/hooks/useDataLoader', () => ({
  subscribeStreamEvent: (type: string, handler: (event: MessageEvent) => void) => {
    mocks.streamHandlers.set(type, handler);
    return () => mocks.streamHandlers.delete(type);
  },
}));

const { default: NewsFeedScenarios } = await import('../../../../../admin/components/profile/news_feed/NewsFeedScenarios');
const { MESSAGING$ } = await import('../../../../../utils/Environment');

const HUB_URL = 'https://hub.example.com';
const VISIT_KEY = 'visit-1';

const buildScenario = (id: string, title: string): NewsFeedItemOutput => ({
  news_feed_item_id: id,
  news_feed_item_hub_id: `hub-${id}`,
  news_feed_item_is_read: false,
  news_feed_item_type: 'RESOURCE_SCENARIO',
  news_feed_item_title: title,
  news_feed_item_creation_date: '2026-03-15T12:00:00Z',
  news_feed_item_tags: ['ransomware'],
  news_feed_item_url_path: `/scenarios/${id}`,
  news_feed_item_metadata: [],
});

const answer = (content: NewsFeedItemOutput[]) => ({ data: { content } });

const renderScenarios = () => render(
  <IntlProvider locale="en" onError={() => {}}>
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <UserContext.Provider
          value={{
            me: {} as User,
            settings: {
              xtm_hub_url: HUB_URL,
              platform_id: 'platform-1',
            } as PlatformSettings,
            isXTMHubAccessible: true,
            userTenants: [],
            currentUserTenant: null,
            switchUserTenant: async () => {},
            reloadUserTenants: async () => {},
          }}
        >
          <NewsFeedScenarios visitKey={VISIT_KEY} />
        </UserContext.Provider>
      </TooltipProvider>
    </ThemeProvider>
  </IntlProvider>,
);

describe('NewsFeedScenarios', () => {
  beforeAll(() => {
    if (!('ResizeObserver' in globalThis)) {
      (globalThis as unknown as { ResizeObserver: unknown }).ResizeObserver = class {
        observe() {}

        disconnect() {}
      };
    }
  });

  beforeEach(() => {
    mocks.searchMyNewsFeedItems.mockResolvedValue(answer([
      buildScenario('1', 'Ransomware double extortion'),
      buildScenario('2', 'Phishing campaign'),
    ]));
    mocks.markAllMyNewsFeedItemsRead.mockResolvedValue({});
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
    mocks.streamHandlers.clear();
  });

  it('searches only the resources, the newest first, up to 100 of them', async () => {
    // Act
    renderScenarios();
    await screen.findByRole('table');

    // Assert
    expect(mocks.searchMyNewsFeedItems).toHaveBeenCalledTimes(1);
    const [input, notifyError, category] = mocks.searchMyNewsFeedItems.mock.calls[0];
    expect(category).toBe('RESOURCE');
    expect(notifyError).toBe(false);
    expect(input.size).toBe(100);
    expect(input.sorts).toEqual([{
      property: 'news_feed_item_creation_date',
      direction: 'DESC',
    }]);
  });

  it('lists only the scenarios among the resources', async () => {
    // Arrange
    mocks.searchMyNewsFeedItems.mockResolvedValue(answer([
      buildScenario('1', 'Ransomware double extortion'),
      {
        ...buildScenario('2', 'Another resource'),
        news_feed_item_type: 'RESOURCE_OTHER' as NewsFeedItemOutput['news_feed_item_type'],
      },
    ]));

    // Act
    renderScenarios();
    await screen.findByText('Ransomware double extortion');

    // Assert
    expect(screen.queryByText('Another resource')).not.toBeInTheDocument();
  });

  it('marks the resources read once the list has loaded, then refreshes the counter', async () => {
    // Arrange
    const refreshCounter = vi.fn();
    const subscription = MESSAGING$.refreshNewsFeedUnreadCount.subscribe(refreshCounter);

    // Act
    renderScenarios();
    await waitFor(() => expect(refreshCounter).toHaveBeenCalledTimes(1));

    // Assert
    expect(mocks.markAllMyNewsFeedItemsRead).toHaveBeenCalledTimes(1);
    expect(mocks.markAllMyNewsFeedItemsRead).toHaveBeenCalledWith('RESOURCE');
    subscription.unsubscribe();
  });

  it('marks nothing read when the list cannot be loaded', async () => {
    // Arrange
    mocks.searchMyNewsFeedItems.mockRejectedValue(new Error('unavailable'));

    // Act
    renderScenarios();
    await screen.findByRole('alert');

    // Assert
    expect(mocks.markAllMyNewsFeedItemsRead).not.toHaveBeenCalled();
  });

  it('links to the scenario library of XTM Hub, telling it the platform', async () => {
    // Act
    renderScenarios();
    await screen.findByRole('table');

    // Assert
    const link = screen.getByRole('link', { name: /See all scenarios/ });
    const url = new URL(link.getAttribute('href') as string);
    expect(url.origin).toBe(HUB_URL);
    expect(url.pathname).toBe('/redirect/openaev_scenarios');
    expect(url.searchParams.get('platform_id')).toBe('platform-1');
    expect(link).toHaveAttribute('target', '_blank');
  });

  it('filters the scenarios by title', async () => {
    // Arrange
    renderScenarios();
    await screen.findByText('Ransomware double extortion');

    // Act
    fireEvent.change(screen.getByRole('searchbox', { name: 'Search scenarios' }), { target: { value: 'phishing' } });

    // Assert
    expect(screen.queryByText('Ransomware double extortion')).not.toBeInTheDocument();
    expect(screen.getByText('Phishing campaign')).toBeInTheDocument();
  });
});
