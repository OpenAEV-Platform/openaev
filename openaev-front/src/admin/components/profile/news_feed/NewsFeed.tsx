import { Text } from '@filigran/design-system';

import { type NewsFeedCategory } from '../../../../actions/news_feed/news-feed-actions';
import Breadcrumbs from '../../../../components/Breadcrumbs';
import { useFormatter } from '../../../../components/i18n';
import useAuth from '../../../../utils/hooks/useAuth';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import useNewsFeedUnreadCount from '../../nav/useNewsFeedUnreadCount';
import NewsFeedBlogPosts from './NewsFeedBlogPosts';
import NewsFeedGithubReleases from './NewsFeedGithubReleases';
import NewsFeedHubBanner, { type NewsFeedHubBannerVariant } from './NewsFeedHubBanner';
import NewsFeedScenarios from './NewsFeedScenarios';
import NewsFeedSettings from './NewsFeedSettings';
import NewsFeedTabs, { type NewsFeedTab } from './NewsFeedTabs';
import {
  NEWS_FEED_BLOG_POST_TYPE,
  NEWS_FEED_CATEGORIES,
  NEWS_FEED_GITHUB_RELEASE_TYPE,
  NEWS_FEED_PRODUCT_RELEASE_TYPE,
  NEWS_FEED_SCENARIO_TYPE,
} from './newsFeedUtils';
import useMarkNewsFeedItemsRead, { type NewsFeedItemsToMark } from './useMarkNewsFeedItemsRead';
import useNewsFeedSettings from './useNewsFeedSettings';
import useNewsFeedVisitKey from './useNewsFeedVisitKey';

interface Props { tab: NewsFeedTab }

/**
 * The categories a visit marks read: those of the tab displayed, and those no tab shows. When the scenarios tab exists,
 * its list marks the scenarios read once it has loaded, so they are not here.
 */
const buildItemsToMark = (
  displayedTab: NewsFeedTab | undefined,
  isBlogPostAvailable: boolean,
  isScenarioAvailable: boolean,
  isReleaseAvailable: boolean,
): NewsFeedItemsToMark => {
  const categories = new Set<NewsFeedCategory>();
  if (displayedTab === 'blog_posts' || !isBlogPostAvailable) {
    categories.add(NEWS_FEED_CATEGORIES.BLOG_POST);
  }
  if (!isScenarioAvailable) {
    categories.add(NEWS_FEED_CATEGORIES.RESOURCE);
  }
  if (displayedTab === 'github_releases' || !isReleaseAvailable) {
    categories.add(NEWS_FEED_CATEGORIES.GITHUB_RELEASE);
  }
  return [...categories];
};

/**
 * The settings are loaded for every tab: they tell whether XTM Hub provisions blogposts and releases, and whether
 * the banner inviting to connect XTM Hub shows. As on OpenCTI, a platform that lost its connectivity gets the banner
 * too. One that cannot reach XTM Hub, and a user who cannot connect it, get it without the way to connect.
 *
 * A tab only exists when XTM Hub provisions its type. The page of a missing tab shows the first tab that exists,
 * the settings when there is none.
 *
 * A visit of a tab with items marks the items it shows read, each category on its own as on OpenCTI, and the types XTM
 * Hub does not provision, which no tab shows, so that the top bar counter goes back to 0. Provisioned scenarios are only
 * marked read by their own tab, once its list has loaded.
 */
const NewsFeed = ({ tab }: Props) => {
  const { t } = useFormatter();
  const ability = useAbility();
  // Changes on every navigation to the page, including a click on a link to the page already shown, but
  // not when the list writes its own search to the URL.
  const visitKey = useNewsFeedVisitKey();
  // Same permission as the connect flow: a user without it is told to ask an administrator instead.
  const canConnectXtmHub = ability.can(ACTIONS.MANAGE, SUBJECTS.TENANT_SETTINGS);
  const { settings: platformSettings } = useAuth();
  const isXtmHubUnreachable = platformSettings.xtm_hub_reachable === false;
  const {
    settings,
    failed,
    saving,
    updateSubscribedTypes,
  } = useNewsFeedSettings();

  const availableTypes = settings?.news_feed_settings_available_types ?? [];
  const isBlogPostAvailable = availableTypes.includes(NEWS_FEED_BLOG_POST_TYPE);
  const isScenarioAvailable = availableTypes.includes(NEWS_FEED_SCENARIO_TYPE);
  // Both release types share the Last releases tab.
  const isReleaseAvailable = availableTypes.includes(NEWS_FEED_GITHUB_RELEASE_TYPE) || availableTypes.includes(NEWS_FEED_PRODUCT_RELEASE_TYPE);
  // The count of a tab is only fetched when the tab exists.
  const unreadBlogPostsCount = useNewsFeedUnreadCount(NEWS_FEED_CATEGORIES.BLOG_POST, isBlogPostAvailable);
  const unreadScenariosCount = useNewsFeedUnreadCount(NEWS_FEED_CATEGORIES.RESOURCE, isScenarioAvailable);
  const unreadGithubReleasesCount = useNewsFeedUnreadCount(NEWS_FEED_CATEGORIES.GITHUB_RELEASE, isReleaseAvailable);
  let displayedTab: NewsFeedTab | undefined = tab;
  const isTabMissing = (tab === 'blog_posts' && !isBlogPostAvailable)
    || (tab === 'scenarios' && !isScenarioAvailable)
    || (tab === 'github_releases' && !isReleaseAvailable);
  if (isTabMissing) {
    // Until the settings tell, no tab is shown as current.
    if (!settings && !failed) {
      displayedTab = undefined;
    } else if (isBlogPostAvailable) {
      displayedTab = 'blog_posts';
    } else if (isScenarioAvailable) {
      displayedTab = 'scenarios';
    } else {
      displayedTab = isReleaseAvailable ? 'github_releases' : 'settings';
    }
  }
  // Only the visit of a tab with items marks them read, once the settings tell what the page shows. It follows the tab
  // displayed, not the route: a missing tab falls back to another one.
  const itemsToMark = buildItemsToMark(displayedTab, isBlogPostAvailable, isScenarioAvailable, isReleaseAvailable);
  useMarkNewsFeedItemsRead(tab !== 'settings' && settings !== null, visitKey, itemsToMark);

  let bannerVariant: NewsFeedHubBannerVariant | null = null;
  if (isXtmHubUnreachable) {
    bannerVariant = 'unreachable';
  } else if (settings && !settings.news_feed_settings_hub_connected) {
    bannerVariant = canConnectXtmHub ? 'connect' : 'ask_administrator';
  }

  return (
    <>
      <Breadcrumbs
        variant="standard"
        elements={[{
          label: t('XTM Hub News Feed'),
          current: true,
        }]}
      />
      <Text variant="title-xl" as="h1" style={{ margin: '24px 0' }}>{t('XTM Hub News Feed')}</Text>
      {bannerVariant && <NewsFeedHubBanner variant={bannerVariant} />}
      <NewsFeedTabs
        current={displayedTab}
        blogPostsAvailable={isBlogPostAvailable}
        unreadBlogPostsCount={unreadBlogPostsCount}
        scenariosAvailable={isScenarioAvailable}
        unreadScenariosCount={unreadScenariosCount}
        githubReleasesAvailable={isReleaseAvailable}
        unreadGithubReleasesCount={unreadGithubReleasesCount}
      />
      <div style={{ marginTop: 20 }}>
        {/* The blogposts are keyed on the visit: coming back to the page reloads them, so a new one shows up. */}
        {displayedTab === 'blog_posts' && <NewsFeedBlogPosts key={visitKey} />}
        {displayedTab === 'scenarios' && <NewsFeedScenarios key={visitKey} visitKey={visitKey} />}
        {displayedTab === 'github_releases' && <NewsFeedGithubReleases key={visitKey} />}
        {displayedTab === 'settings' && (
          <NewsFeedSettings
            settings={settings}
            failed={failed}
            saving={saving}
            onChange={updateSubscribedTypes}
          />
        )}
      </div>
    </>
  );
};

export default NewsFeed;
