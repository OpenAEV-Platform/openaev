import { CellTowerOutlined, IntegrationInstructionsOutlined } from '@mui/icons-material';

import type { NewsFeedCategory } from '../../../../actions/news_feed/news-feed-actions';
import type { NewsFeedItemMetadataOutput, NewsFeedItemOutput } from '../../../../utils/api-types';
import { XTM_HUB_DEFAULT_URL } from '../../../../utils/Environment';

/** The news feed type of the blogposts. */
export const NEWS_FEED_BLOG_POST_TYPE = 'BLOG_POST';

/** The news feed type of the OpenAEV GitHub releases. */
export const NEWS_FEED_GITHUB_RELEASE_TYPE = 'GITHUB_RELEASE';

/** The news feed type of the OpenAEV product releases. */
export const NEWS_FEED_PRODUCT_RELEASE_TYPE = 'PRODUCT_RELEASE';

/** The icon of each release type, the same wherever a release shows. */
export const NEWS_FEED_RELEASE_ICONS = {
  [NEWS_FEED_GITHUB_RELEASE_TYPE]: IntegrationInstructionsOutlined,
  [NEWS_FEED_PRODUCT_RELEASE_TYPE]: CellTowerOutlined,
} as const;

/** The news feed type of the scenarios XTM Hub provisions. */
export const NEWS_FEED_SCENARIO_TYPE = 'RESOURCE_SCENARIO';

/** The releases page of OpenAEV on GitHub: not a link of XTM Hub, it does not go through the redirect. */
export const NEWS_FEED_GITHUB_RELEASES_URL = 'https://github.com/OpenAEV-Platform/openaev/releases';

/** The categories the items are read, and counted unread, by: not types, GITHUB_RELEASE gathers both release types and RESOURCE every other type. */
export const NEWS_FEED_CATEGORIES = {
  BLOG_POST: 'BLOG_POST',
  GITHUB_RELEASE: 'GITHUB_RELEASE',
  RESOURCE: 'RESOURCE',
} as const satisfies Record<NewsFeedCategory, NewsFeedCategory>;

// The path comes from XTM Hub data: only a link that stays on the XTM Hub origin is rendered.
const buildHubUrl = (urlPath: string, hubUrl: string): string | null => {
  try {
    const base = new URL(hubUrl);
    const url = new URL(urlPath, base);
    const isWeb = url.protocol === 'https:' || url.protocol === 'http:';
    return isWeb && url.origin === base.origin ? url.toString() : null;
  } catch {
    return null;
  }
};

/** The XTM Hub page of a path, on the XTM Hub configured on the platform or the default one. */
export const buildConfiguredHubUrl = (urlPath: string | undefined, configuredHubUrl: string | undefined): string | null => (
  urlPath ? buildHubUrl(urlPath, configuredHubUrl ?? XTM_HUB_DEFAULT_URL) : null
);

/**
 * The XTM Hub redirect to a blogpost or a GitHub release, which tells the Hub the platform the reader comes from. The
 * tracking of the campaign is in the path XTM Hub sends.
 */
export const buildHubRedirectUrl = (urlPath: string | undefined, configuredHubUrl: string | undefined, platformId: string | undefined): string | null => {
  const hubUrl = buildConfiguredHubUrl(urlPath, configuredHubUrl);
  if (!hubUrl) {
    return null;
  }
  const url = new URL(hubUrl);
  if (platformId) {
    url.searchParams.append('platform_id', platformId);
  }
  return url.toString();
};

/** The metadata of a blogpost or a release that XTM Hub sends, and the card or the table displays. */
export const NEWS_FEED_METADATA_KEYS = {
  DESCRIPTION: 'description',
  IMAGE_URL: 'image_url',
  IMAGE_ALT: 'image_alt',
  AUTHOR_NAMES: 'author_names',
  READ_MINUTES: 'read_minutes',
  PRODUCT_VERSION: 'product_version',
  PRODUCT_VERSIONS: 'product_versions',
} as const;

/** The value of a metadata, `undefined` when it is missing or empty: every metadata is optional. */
type NewsFeedMetadataKey = typeof NEWS_FEED_METADATA_KEYS[keyof typeof NEWS_FEED_METADATA_KEYS];

export const getNewsFeedMetadataValue = (metadata: NewsFeedItemMetadataOutput[] | undefined, key: NewsFeedMetadataKey): string | undefined => {
  const value = metadata?.find(entry => entry.news_feed_item_metadata_key === key)?.news_feed_item_metadata_value;
  return value || undefined;
};

/**
 * A JSON array of strings serialized as a string by XTM Hub (`author_names`, `product_versions`).
 * Anything that is not a JSON array (invalid JSON, an object, a string...) gives no entry.
 */
export const parseNewsFeedStringList = (rawList: string | undefined): string[] => {
  if (!rawList) {
    return [];
  }
  try {
    const parsed: unknown = JSON.parse(rawList);
    if (!Array.isArray(parsed)) {
      return [];
    }
    return parsed
      .filter((entry): entry is string => typeof entry === 'string')
      .map(entry => entry.trim())
      .filter(entry => entry.length > 0);
  } catch {
    return [];
  }
};

export interface NewsFeedReleaseEntry {
  release: NewsFeedItemOutput;
  /** The GitHub releases a product release groups, none for a GitHub release listed on its own. */
  githubReleases: NewsFeedItemOutput[];
}

export const isNewsFeedProductRelease = (release: NewsFeedItemOutput): boolean => release.news_feed_item_type === NEWS_FEED_PRODUCT_RELEASE_TYPE;

const getReleaseVersion = (release: NewsFeedItemOutput): string | undefined => (
  getNewsFeedMetadataValue(release.news_feed_item_metadata, NEWS_FEED_METADATA_KEYS.PRODUCT_VERSION)?.trim()
);

/**
 * Groups each GitHub release under the newest product release listing its version. The releases are given newest first:
 * the product releases and the GitHub releases none of them lists keep that order, as do the releases of a group.
 */
export const groupNewsFeedReleases = (releases: NewsFeedItemOutput[]): NewsFeedReleaseEntry[] => {
  const groupByVersion = new Map<string, NewsFeedReleaseEntry>();
  const entries = releases.map((release) => {
    const entry: NewsFeedReleaseEntry = {
      release,
      githubReleases: [],
    };
    if (isNewsFeedProductRelease(release)) {
      parseNewsFeedStringList(getNewsFeedMetadataValue(release.news_feed_item_metadata, NEWS_FEED_METADATA_KEYS.PRODUCT_VERSIONS))
        .filter(version => !groupByVersion.has(version))
        .forEach(version => groupByVersion.set(version, entry));
    }
    return entry;
  });
  return entries.filter(({ release }) => {
    if (isNewsFeedProductRelease(release)) {
      return true;
    }
    const version = getReleaseVersion(release);
    const group = version ? groupByVersion.get(version) : undefined;
    group?.githubReleases.push(release);
    return !group;
  });
};

/**
 * Keeps the releases whose title or version matches the search. A product release matching by title keeps all its GitHub
 * releases; a matching GitHub release, or a version the product release lists, keeps it around its matching ones only.
 */
export const searchNewsFeedReleases = (entries: NewsFeedReleaseEntry[], search: string): NewsFeedReleaseEntry[] => {
  const term = search.trim().toLowerCase();
  if (!term) {
    return entries;
  }
  const matches = (release: NewsFeedItemOutput) => [release.news_feed_item_title, getReleaseVersion(release)]
    .some(text => text?.toLowerCase().includes(term));
  return entries.flatMap((entry) => {
    if (matches(entry.release)) {
      return [entry];
    }
    const githubReleases = entry.githubReleases.filter(matches);
    const listsVersion = parseNewsFeedStringList(getNewsFeedMetadataValue(entry.release.news_feed_item_metadata, NEWS_FEED_METADATA_KEYS.PRODUCT_VERSIONS))
      .some(version => version.toLowerCase().includes(term));
    return githubReleases.length > 0 || listsVersion
      ? [{
          ...entry,
          githubReleases,
        }]
      : [];
  });
};

/** `read_minutes` is serialized as a string by XTM Hub: only a positive integer is displayed. */
export const parseNewsFeedReadMinutes = (rawReadMinutes: string | undefined): number | undefined => {
  if (!rawReadMinutes || !/^\d+$/.test(rawReadMinutes.trim())) {
    return undefined;
  }
  const minutes = Number(rawReadMinutes);
  return minutes > 0 ? minutes : undefined;
};

const FILIGRAN_BLOG_URL = 'https://filigran.io/blog';
const FILIGRAN_STAGING_BLOG_URL = 'https://staging.filigran.io/blog';
// The product, as XTM Hub names it in the links it builds: not the installation.
const NEWS_FEED_UTM_SOURCE = 'openaev';

/**
 * Link of the "See all" button of the blogposts: the Filigran blog (staging blog when the platform is linked to a
 * staging XTM Hub), tagged with the UTM of the news feed, whose source is the product, not the installation. This link
 * does not go through the XTM Hub redirect.
 */
export const buildNewsFeedBlogSeeAllUrl = (configuredHubUrl: string | undefined): string => {
  let isStaging = false;
  try {
    isStaging = /(^|\.)staging\./.test(new URL(configuredHubUrl ?? XTM_HUB_DEFAULT_URL).hostname);
  } catch {
    // malformed XTM Hub URL: the production blog
  }
  const url = new URL(isStaging ? FILIGRAN_STAGING_BLOG_URL : FILIGRAN_BLOG_URL);
  url.searchParams.append('utm_source', NEWS_FEED_UTM_SOURCE);
  url.searchParams.append('utm_medium', 'newsfeed');
  url.searchParams.append('utm_campaign', 'blog_posts');
  url.searchParams.append('utm_content', 'see_all');
  return url.toString();
};
