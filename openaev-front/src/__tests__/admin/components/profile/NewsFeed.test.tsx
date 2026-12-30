import '@testing-library/jest-dom/vitest';

import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import { Link, MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { type NewsFeedSettingsOutput } from '../../../../utils/api-types';

let canManageTenantSettings = true;
let xtmHubReachable = true;
const {
  mockFetchSettings,
  mockUpdateSettings,
  mockMarkAllRead,
  mockNotifyError,
  mockNotifyErrorHandler,
} = vi.hoisted(() => ({
  mockFetchSettings: vi.fn(),
  mockUpdateSettings: vi.fn(),
  mockMarkAllRead: vi.fn(),
  mockNotifyError: vi.fn(),
  mockNotifyErrorHandler: vi.fn(),
}));

vi.mock('../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: (action: string, subject: string) => canManageTenantSettings && action === 'MANAGE' && subject === 'TENANT_SETTINGS' }) }));
vi.mock('../../../../utils/hooks/useAuth', () => ({ default: () => ({ settings: { xtm_hub_reachable: xtmHubReachable } }) }));
vi.mock('../../../../actions/news_feed/news-feed-actions', () => ({
  fetchMyNewsFeedSettings: mockFetchSettings,
  updateMyNewsFeedSettings: mockUpdateSettings,
  markAllMyNewsFeedItemsRead: mockMarkAllRead,
}));
vi.mock(import('../../../../utils/Environment'), async (importOriginal) => {
  const original = await importOriginal();
  return {
    ...original,
    MESSAGING$: {
      ...original.MESSAGING$,
      notifyError: mockNotifyError,
    },
  };
});
vi.mock('../../../../utils/error/errorHandlerUtil', () => ({ notifyErrorHandler: mockNotifyErrorHandler }));
const { mockBlogPostsMounted, mockUnreadCount } = vi.hoisted(() => ({
  mockBlogPostsMounted: vi.fn(),
  mockUnreadCount: vi.fn(),
}));
vi.mock('../../../../admin/components/profile/news_feed/NewsFeedBlogPosts', async () => {
  const { useEffect } = await import('react');
  const NewsFeedBlogPosts = () => {
    useEffect(() => mockBlogPostsMounted(), []);
    return <div data-testid="news-feed-blog-posts" />;
  };
  return { default: NewsFeedBlogPosts };
});
vi.mock('../../../../admin/components/profile/news_feed/NewsFeedGithubReleases', () => ({ default: () => <div data-testid="news-feed-github-releases" /> }));
vi.mock('../../../../admin/components/profile/news_feed/NewsFeedScenarios', () => ({ default: () => <div data-testid="news-feed-scenarios" /> }));
vi.mock('../../../../admin/components/nav/useNewsFeedUnreadCount', () => ({ default: mockUnreadCount }));

const { default: NewsFeed } = await import('../../../../admin/components/profile/news_feed/NewsFeed');
const { MESSAGING$ } = await import('../../../../utils/Environment');

const DISCONNECTED = 'XTM Hub is disconnected';
const ENABLE_HUB = 'Enable XTM Hub News Feed notifications';
const ENABLE_RELEASES = 'Enable Last releases notifications';
const ENABLE_BLOG_POSTS = 'Enable Blogposts notifications';
const TOP_BAR_LINK = 'Top bar icon';

const buildSettings = (overrides: Partial<NewsFeedSettingsOutput> = {}): NewsFeedSettingsOutput => ({
  news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO'],
  news_feed_settings_hub_registered: true,
  news_feed_settings_hub_connected: true,
  news_feed_settings_available_types: ['RESOURCE_SCENARIO', 'BLOG_POST', 'GITHUB_RELEASE'],
  ...overrides,
});

const WITHOUT_BLOG_POSTS = buildSettings({ news_feed_settings_available_types: ['RESOURCE_SCENARIO'] });

const renderPage = (tab: 'blog_posts' | 'github_releases' | 'settings') => render(
  <MemoryRouter>
    <IntlProvider locale="en" onError={() => {}}>
      <ThemeProvider theme={createTheme()}>
        <Link to="/admin/profile/news-feed">{TOP_BAR_LINK}</Link>
        <NewsFeed tab={tab} />
      </ThemeProvider>
    </IntlProvider>
  </MemoryRouter>,
);

describe('NewsFeed page', () => {
  beforeEach(() => {
    canManageTenantSettings = true;
    xtmHubReachable = true;
    mockFetchSettings.mockResolvedValue({ data: buildSettings() });
    mockMarkAllRead.mockResolvedValue({});
    mockUnreadCount.mockReturnValue(0);
    mockUpdateSettings.mockImplementation(async input => ({ data: buildSettings({ news_feed_settings_subscribed_types: input.news_feed_settings_subscribed_types }) }));
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  describe('unread items', () => {
    it('marks the blogposts read once under the Blogpost tab, then refreshes the counter', async () => {
      const refreshCounter = vi.fn();
      const subscription = MESSAGING$.refreshNewsFeedUnreadCount.subscribe(refreshCounter);
      renderPage('blog_posts');
      await waitFor(() => expect(refreshCounter).toHaveBeenCalledTimes(1));
      expect(mockMarkAllRead).toHaveBeenCalledTimes(1);
      expect(mockMarkAllRead).toHaveBeenCalledWith('BLOG_POST');
      subscription.unsubscribe();
    });

    it('does not mark the resources read, the scenarios list does it once loaded', async () => {
      renderPage('blog_posts');
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(1));
      expect(mockMarkAllRead).not.toHaveBeenCalledWith('RESOURCE');
    });

    it('marks the resources read when XTM Hub provisions no scenario, as no tab shows them', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['BLOG_POST', 'GITHUB_RELEASE'] }) });
      renderPage('blog_posts');
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(2));
      expect(mockMarkAllRead).toHaveBeenCalledWith('BLOG_POST');
      expect(mockMarkAllRead).toHaveBeenCalledWith('RESOURCE');
    });

    it('marks only the GitHub releases read under the Last releases tab', async () => {
      renderPage('github_releases');
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(1));
      expect(mockMarkAllRead).toHaveBeenCalledWith('GITHUB_RELEASE');
    });

    it('marks the GitHub releases read too under the Blogpost tab when XTM Hub provisions no release, as no tab shows them', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }) });
      renderPage('blog_posts');
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(2));
      expect(mockMarkAllRead).toHaveBeenCalledWith('BLOG_POST');
      expect(mockMarkAllRead).toHaveBeenCalledWith('GITHUB_RELEASE');
    });

    it('marks the blogposts, which no tab shows, when the page falls back to the scenarios', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['RESOURCE_SCENARIO', 'GITHUB_RELEASE'] }) });
      renderPage('blog_posts');
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(1));
      expect(screen.getByTestId('news-feed-scenarios')).toBeInTheDocument();
      expect(mockMarkAllRead).toHaveBeenCalledWith('BLOG_POST');
    });

    it('marks the types no tab shows read when XTM Hub provisions no blogpost and no release', async () => {
      mockFetchSettings.mockResolvedValue({ data: WITHOUT_BLOG_POSTS });
      renderPage('blog_posts');
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(2));
      expect(mockMarkAllRead).toHaveBeenCalledWith('BLOG_POST');
      expect(mockMarkAllRead).toHaveBeenCalledWith('GITHUB_RELEASE');
      expect(mockMarkAllRead).not.toHaveBeenCalledWith('RESOURCE');
    });

    it('marks nothing read before it knows whether XTM Hub provisions blogposts', async () => {
      mockFetchSettings.mockRejectedValue(new Error('boom'));
      renderPage('blog_posts');
      await screen.findByText('Error');
      expect(mockMarkAllRead).not.toHaveBeenCalled();
    });

    it('marks the blogposts read and reloads them again when the user navigates to the page already shown', async () => {
      renderPage('blog_posts');
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(1));
      expect(mockBlogPostsMounted).toHaveBeenCalledTimes(1);
      fireEvent.click(screen.getByRole('link', { name: TOP_BAR_LINK }));
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(2));
      expect(mockBlogPostsMounted).toHaveBeenCalledTimes(2);
    });

    it('does not mark anything read when navigating to the page under the Settings tab', async () => {
      renderPage('settings');
      await screen.findByRole('switch', { name: ENABLE_HUB });
      fireEvent.click(screen.getByRole('link', { name: TOP_BAR_LINK }));
      await screen.findByRole('switch', { name: ENABLE_HUB });
      expect(mockMarkAllRead).not.toHaveBeenCalled();
    });

    it('does not mark anything read under the Settings tab', async () => {
      renderPage('settings');
      await screen.findByRole('switch', { name: ENABLE_HUB });
      expect(mockMarkAllRead).not.toHaveBeenCalled();
    });

    it('refreshes the counter when only one category could be marked read', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }) });
      mockMarkAllRead.mockImplementation(async (category?: string) => {
        if (category === 'GITHUB_RELEASE') {
          throw new Error('unavailable');
        }
        return {};
      });
      const refreshCounter = vi.fn();
      const subscription = MESSAGING$.refreshNewsFeedUnreadCount.subscribe(refreshCounter);
      renderPage('blog_posts');
      await waitFor(() => expect(refreshCounter).toHaveBeenCalledTimes(1));
      expect(mockMarkAllRead).toHaveBeenCalledTimes(2);
      expect(mockNotifyError).not.toHaveBeenCalled();
      subscription.unsubscribe();
    });

    it('keeps the counter and the page when the items cannot be marked read', async () => {
      mockMarkAllRead.mockRejectedValue(new Error('unavailable'));
      const refreshCounter = vi.fn();
      const subscription = MESSAGING$.refreshNewsFeedUnreadCount.subscribe(refreshCounter);
      renderPage('blog_posts');
      await waitFor(() => expect(mockMarkAllRead).toHaveBeenCalledTimes(1));
      expect(screen.getByTestId('news-feed-blog-posts')).toBeInTheDocument();
      expect(refreshCounter).not.toHaveBeenCalled();
      expect(mockNotifyError).not.toHaveBeenCalled();
      expect(mockNotifyErrorHandler).not.toHaveBeenCalled();
      subscription.unsubscribe();
    });
  });

  describe('header', () => {
    it('is titled XTM Hub News Feed in the breadcrumbs', () => {
      renderPage('blog_posts');
      expect(within(screen.getByRole('navigation')).getByText('XTM Hub News Feed')).toBeInTheDocument();
    });

    it('shows the XTM Hub News Feed title over the tabs', () => {
      renderPage('blog_posts');
      expect(screen.getByRole('heading', {
        level: 1,
        name: 'XTM Hub News Feed',
      })).toBeInTheDocument();
    });
  });

  describe('settings outline', () => {
    it('titles the settings under the page title, as a level 2 heading', async () => {
      renderPage('settings');
      await screen.findByRole('switch', { name: ENABLE_HUB });
      expect(screen.getByRole('heading', {
        level: 1,
        name: 'XTM Hub News Feed',
      })).toBeInTheDocument();
      expect(screen.getByRole('heading', {
        level: 2,
        name: 'XTM Hub News feed settings',
      })).toBeInTheDocument();
    });
  });

  describe('tabs', () => {
    it('shows the blogposts under the Blogpost tab, and no tab of the resources', async () => {
      renderPage('blog_posts');
      expect(await screen.findByTestId('news-feed-blog-posts')).toBeInTheDocument();
      expect(screen.getByRole('tab', { name: /Blogpost/ })).toHaveAttribute('aria-current', 'page');
      expect(screen.getByRole('tab', { name: 'Settings' })).not.toHaveAttribute('aria-current');
      expect(screen.queryByRole('tab', { name: 'News feed' })).not.toBeInTheDocument();
    });

    it('links both tabs to their route', async () => {
      renderPage('blog_posts');
      expect(await screen.findByRole('tab', { name: /Blogpost/ })).toHaveAttribute('href', '/admin/profile/news-feed');
      expect(screen.getByRole('tab', { name: 'Settings' })).toHaveAttribute('href', '/admin/profile/news-feed/settings');
    });

    it('shows the unread blogposts on the Blogpost tab', async () => {
      mockUnreadCount.mockReturnValue(4);
      renderPage('settings');
      const tab = await screen.findByRole('tab', { name: /Blogpost/ });
      expect(within(tab).getByText('4')).toBeInTheDocument();
      expect(mockUnreadCount).toHaveBeenCalledWith('BLOG_POST', true);
    });

    it('shows the GitHub releases under the Last releases tab, linked to its route', async () => {
      renderPage('github_releases');
      expect(await screen.findByTestId('news-feed-github-releases')).toBeInTheDocument();
      expect(screen.queryByTestId('news-feed-blog-posts')).not.toBeInTheDocument();
      const tab = screen.getByRole('tab', { name: /Last releases/ });
      expect(tab).toHaveAttribute('aria-current', 'page');
      expect(tab).toHaveAttribute('href', '/admin/profile/news-feed/github-releases');
    });

    it('shows the unread GitHub releases on the Last releases tab', async () => {
      mockUnreadCount.mockImplementation((category?: string) => (category === 'GITHUB_RELEASE' ? 3 : 0));
      renderPage('settings');
      const tab = await screen.findByRole('tab', { name: /Last releases/ });
      expect(within(tab).getByText('3')).toBeInTheDocument();
      expect(mockUnreadCount).toHaveBeenCalledWith('GITHUB_RELEASE', true);
    });

    it('does not count the unread items of a tab XTM Hub does not provision', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }) });
      renderPage('blog_posts');
      expect(await screen.findByTestId('news-feed-blog-posts')).toBeInTheDocument();
      expect(mockUnreadCount).toHaveBeenLastCalledWith('GITHUB_RELEASE', false);
      expect(mockUnreadCount).toHaveBeenCalledWith('BLOG_POST', true);
    });

    it('has the Last releases tab when XTM Hub provisions product releases only', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['BLOG_POST', 'PRODUCT_RELEASE'] }) });
      renderPage('github_releases');
      expect(await screen.findByTestId('news-feed-github-releases')).toBeInTheDocument();
    });

    it('has no Last releases tab when XTM Hub provisions no release, and shows the blogposts instead of its page', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }) });
      renderPage('github_releases');
      expect(await screen.findByTestId('news-feed-blog-posts')).toBeInTheDocument();
      expect(screen.queryByRole('tab', { name: /Last releases/ })).not.toBeInTheDocument();
      expect(screen.queryByTestId('news-feed-github-releases')).not.toBeInTheDocument();
    });

    it('falls back to the scenarios when XTM Hub provisions no blogpost', async () => {
      mockFetchSettings.mockResolvedValue({ data: WITHOUT_BLOG_POSTS });
      renderPage('blog_posts');
      expect(await screen.findByTestId('news-feed-scenarios')).toBeInTheDocument();
      expect(screen.queryByRole('tab', { name: /Blogpost/ })).not.toBeInTheDocument();
      expect(screen.getByRole('tab', { name: /Scenarios/ })).toHaveAttribute('aria-current', 'page');
    });

    it('falls back to the GitHub releases when XTM Hub provisions no blogpost and no scenario', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['GITHUB_RELEASE'] }) });
      renderPage('blog_posts');
      expect(await screen.findByTestId('news-feed-github-releases')).toBeInTheDocument();
      expect(screen.getByRole('tab', { name: /Last releases/ })).toHaveAttribute('aria-current', 'page');
    });

    it('falls back to the settings, without a Blogpost tab, when XTM Hub provisions no type', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: [] }) });
      renderPage('blog_posts');
      expect(await screen.findByRole('switch', { name: ENABLE_HUB })).toBeInTheDocument();
      expect(screen.queryByRole('tab', { name: /Blogpost/ })).not.toBeInTheDocument();
      expect(screen.queryByTestId('news-feed-blog-posts')).not.toBeInTheDocument();
      expect(screen.getByRole('tab', { name: 'Settings' })).toHaveAttribute('aria-current', 'page');
    });

    it('shows no panel while it does not know whether XTM Hub provisions blogposts', () => {
      mockFetchSettings.mockReturnValue(new Promise(() => {}));
      renderPage('blog_posts');
      expect(screen.queryByTestId('news-feed-blog-posts')).not.toBeInTheDocument();
      expect(screen.queryByRole('switch')).not.toBeInTheDocument();
      expect(screen.getByRole('tab', { name: 'Settings' })).not.toHaveAttribute('aria-current');
    });

    it('shows the settings, not the blogposts, under the Settings tab', async () => {
      renderPage('settings');
      expect(await screen.findByRole('switch', { name: ENABLE_HUB })).toBeInTheDocument();
      expect(screen.queryByTestId('news-feed-blog-posts')).not.toBeInTheDocument();
      expect(screen.getByRole('tab', { name: 'Settings' })).toHaveAttribute('aria-current', 'page');
    });
  });

  describe('XTM Hub banner', () => {
    it.each(['blog_posts', 'settings'] as const)('invites to connect the product on the %s tab when the tenant is not registered', async (tab) => {
      mockFetchSettings.mockResolvedValue({
        data: buildSettings({
          news_feed_settings_hub_registered: false,
          news_feed_settings_hub_connected: false,
        }),
      });
      renderPage(tab);
      expect(await screen.findByText(DISCONNECTED)).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Connect product to XTM Hub' })).toHaveAttribute('href', '/redirect/connect-xtm-hub');
    });

    it.each(['blog_posts', 'settings'] as const)('asks a user who cannot connect XTM Hub to ask an administrator, with no way to connect, on the %s tab', async (tab) => {
      canManageTenantSettings = false;
      mockFetchSettings.mockResolvedValue({
        data: buildSettings({
          news_feed_settings_hub_registered: false,
          news_feed_settings_hub_connected: false,
        }),
      });
      renderPage(tab);
      expect(await screen.findByText(DISCONNECTED)).toBeInTheDocument();
      expect(screen.getByText('Ask an administrator to connect your product to XTM Hub so you can receive News Feeds')).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: 'Connect product to XTM Hub' })).not.toBeInTheDocument();
    });

    it.each(['blog_posts', 'settings'] as const)('invites to reconnect on the %s tab when the platform lost its connectivity', async (tab) => {
      // still registered, so the news feed keeps being served, but no longer connected
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_hub_connected: false }) });
      renderPage(tab);
      expect(await screen.findByText(DISCONNECTED)).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Connect product to XTM Hub' })).toBeInTheDocument();
    });

    it.each(['blog_posts', 'settings'] as const)('says XTM Hub is unreachable, with no way to connect, on the %s tab', async (tab) => {
      xtmHubReachable = false;
      renderPage(tab);
      expect(await screen.findByText(DISCONNECTED)).toBeInTheDocument();
      expect(screen.getByText('XTM Hub is unreachable and connection can\'t be established')).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: 'Connect product to XTM Hub' })).not.toBeInTheDocument();
    });

    it('says XTM Hub is unreachable to a user who cannot connect XTM Hub too', async () => {
      xtmHubReachable = false;
      canManageTenantSettings = false;
      renderPage('blog_posts');
      expect(await screen.findByText('XTM Hub is unreachable and connection can\'t be established')).toBeInTheDocument();
    });

    it('is not shown when the tenant is registered', async () => {
      renderPage('blog_posts');
      await waitFor(() => expect(mockFetchSettings).toHaveBeenCalled());
      expect(screen.queryByText(DISCONNECTED)).not.toBeInTheDocument();
    });

    it('is not shown while the settings are loading or when they fail to load', async () => {
      mockFetchSettings.mockRejectedValue(new Error('boom'));
      renderPage('blog_posts');
      expect(await screen.findByText('Error')).toBeInTheDocument();
      expect(screen.queryByText(DISCONNECTED)).not.toBeInTheDocument();
    });
  });

  describe('settings', () => {
    it('shows one switch per group, and one per resource and release type', async () => {
      mockFetchSettings.mockResolvedValue({
        data: buildSettings({
          news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO', 'PRODUCT_RELEASE'],
          news_feed_settings_available_types: ['RESOURCE_SCENARIO', 'BLOG_POST', 'GITHUB_RELEASE', 'PRODUCT_RELEASE'],
        }),
      });
      renderPage('settings');
      await screen.findByRole('switch', { name: ENABLE_HUB });
      const switches = screen.getAllByRole('switch');
      expect(switches.map(element => element.getAttribute('aria-checked'))).toEqual(['true', 'true', 'true', 'true', 'false', 'false']);
      [ENABLE_HUB, 'Scenario', ENABLE_RELEASES, 'Product release', 'GitHub release', ENABLE_BLOG_POSTS]
        .forEach((name, index) => expect(switches[index]).toHaveAccessibleName(name));
    });

    it('unsubscribes from the scenarios with their switch', async () => {
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: 'Scenario' }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: [] }, false));
    });

    it('lists every known type but the product releases until XTM Hub told which types it provisions', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: [] }) });
      renderPage('settings');
      expect(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS })).not.toBeChecked();
      expect(screen.getByRole('switch', { name: 'GitHub release' })).toBeInTheDocument();
      expect(screen.queryByRole('switch', { name: 'Product release' })).not.toBeInTheDocument();
      expect(screen.getByRole('switch', { name: 'Scenario' })).toBeInTheDocument();
    });

    it('turns a group switch off when the user is subscribed to none of its listed types', async () => {
      mockFetchSettings.mockResolvedValue({
        data: buildSettings({
          news_feed_settings_subscribed_types: ['PRODUCT_RELEASE'],
          news_feed_settings_available_types: ['GITHUB_RELEASE'],
        }),
      });
      renderPage('settings');
      expect(await screen.findByRole('switch', { name: ENABLE_RELEASES })).not.toBeChecked();
    });

    it('lists only the groups of the types XTM Hub provisions', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_available_types: ['BLOG_POST'] }) });
      renderPage('settings');
      expect(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS })).toBeInTheDocument();
      expect(screen.getAllByRole('switch')).toHaveLength(1);
    });

    it('subscribes to the blogposts when their switch is turned on', async () => {
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }, false));
    });

    it('shows nothing as enabled when the user unsubscribed from everything', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_subscribed_types: [] }) });
      renderPage('settings');
      await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS });
      screen.getAllByRole('switch').forEach(element => expect(element).not.toBeChecked());
    });

    it('unsubscribes from a type when its switch is turned off, and keeps the scenarios', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }) });
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO'] }, false));
      await waitFor(() => expect(screen.getByRole('switch', { name: ENABLE_BLOG_POSTS })).not.toBeChecked());
    });

    it('unsubscribes from a type when its label is clicked', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }) });
      renderPage('settings');
      await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS });
      fireEvent.click(screen.getByText(ENABLE_BLOG_POSTS, { selector: 'label' }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO'] }, false));
    });

    it('unsubscribes from the types of a group when its label is clicked', async () => {
      renderPage('settings');
      await screen.findByRole('switch', { name: ENABLE_HUB });
      fireEvent.click(screen.getByText(ENABLE_HUB));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: [] }, false));
    });

    it('subscribes to a type again when its switch is turned back on', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_subscribed_types: [] }) });
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: ['BLOG_POST'] }, false));
      await waitFor(() => expect(screen.getByRole('switch', { name: ENABLE_BLOG_POSTS })).toBeChecked());
    });

    it('unsubscribes from both release types with the Last releases switch, and keeps the other groups', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO', 'BLOG_POST', 'GITHUB_RELEASE', 'PRODUCT_RELEASE'] }) });
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: ENABLE_RELEASES }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }, false));
    });

    it('subscribes to both release types with the Last releases switch, and to nothing else', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_subscribed_types: [] }) });
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: ENABLE_RELEASES }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: ['PRODUCT_RELEASE', 'GITHUB_RELEASE'] }, false));
    });

    it('unsubscribes from one release type with its own switch', async () => {
      mockFetchSettings.mockResolvedValue({
        data: buildSettings({
          news_feed_settings_subscribed_types: ['GITHUB_RELEASE', 'PRODUCT_RELEASE'],
          news_feed_settings_available_types: ['GITHUB_RELEASE', 'PRODUCT_RELEASE'],
        }),
      });
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: 'Product release' }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: ['GITHUB_RELEASE'] }, false));
    });

    it('keeps the previous state when the save fails', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }) });
      mockUpdateSettings.mockRejectedValue(new Error('boom'));
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS }));
      await waitFor(() => expect(mockUpdateSettings).toHaveBeenCalled());
      await waitFor(() => expect(screen.getByRole('switch', { name: ENABLE_BLOG_POSTS })).not.toBeDisabled());
      expect(screen.getByRole('switch', { name: ENABLE_BLOG_POSTS })).toBeChecked();
    });

    it('explains that the product is no longer connected when the save is refused with a 403', async () => {
      mockFetchSettings.mockResolvedValue({ data: buildSettings({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO', 'BLOG_POST'] }) });
      mockUpdateSettings.mockRejectedValue({ status: 403 });
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS }));
      await waitFor(() => expect(mockNotifyError).toHaveBeenCalledWith('Your OpenAEV product is no longer connected to XTM Hub'));
      expect(mockUpdateSettings).toHaveBeenCalledWith({ news_feed_settings_subscribed_types: ['RESOURCE_SCENARIO'] }, false);
      expect(mockNotifyErrorHandler).not.toHaveBeenCalled();
      expect(screen.getByRole('switch', { name: ENABLE_BLOG_POSTS })).toBeChecked();
    });

    it('lets the generic handler notify any other save failure', async () => {
      const error = new Error('boom');
      mockUpdateSettings.mockRejectedValue(error);
      renderPage('settings');
      fireEvent.click(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS }));
      await waitFor(() => expect(mockNotifyErrorHandler).toHaveBeenCalledWith(error));
      expect(mockNotifyError).not.toHaveBeenCalled();
    });

    it('cannot be changed when the tenant is not registered', async () => {
      mockFetchSettings.mockResolvedValue({
        data: buildSettings({
          news_feed_settings_hub_registered: false,
          news_feed_settings_hub_connected: false,
        }),
      });
      renderPage('settings');
      expect(await screen.findByRole('switch', { name: ENABLE_BLOG_POSTS })).toBeDisabled();
      expect(screen.getByRole('switch', { name: ENABLE_HUB })).toBeDisabled();
    });

    it('shows an error when the settings cannot be loaded', async () => {
      mockFetchSettings.mockRejectedValue(new Error('boom'));
      renderPage('settings');
      expect(await screen.findByText('Error')).toBeInTheDocument();
      expect(screen.queryByRole('switch')).not.toBeInTheDocument();
    });
  });
});
