import { describe, expect, it } from 'vitest';

import {
  buildHubRedirectUrl,
  buildNewsFeedBlogSeeAllUrl,
  getNewsFeedMetadataValue,
  groupNewsFeedReleases,
  parseNewsFeedReadMinutes,
  parseNewsFeedStringList,
  searchNewsFeedReleases,
} from '../../../../../admin/components/profile/news_feed/newsFeedUtils';

const HUB_URL = 'https://hub.example.com';

const buildItem = (id: string, type: 'GITHUB_RELEASE' | 'PRODUCT_RELEASE', date: string, metadata: Record<string, string> = {}) => ({
  news_feed_item_id: id,
  news_feed_item_hub_id: `hub-${id}`,
  news_feed_item_is_read: false,
  news_feed_item_type: type,
  news_feed_item_title: id,
  news_feed_item_creation_date: date,
  news_feed_item_tags: [],
  news_feed_item_metadata: Object.entries(metadata).map(([key, value]) => ({
    news_feed_item_metadata_key: key,
    news_feed_item_metadata_value: value,
  })),
});

const github = (version: string, date: string) => buildItem(version, 'GITHUB_RELEASE', date, { product_version: version });
const product = (id: string, date: string, versions: string) => buildItem(id, 'PRODUCT_RELEASE', date, { product_versions: versions });

const ids = (entries: ReturnType<typeof groupNewsFeedReleases>) => entries.map(({ release, githubReleases }) => [
  release.news_feed_item_id,
  githubReleases.map(githubRelease => githubRelease.news_feed_item_id),
]);

describe('newsFeedUtils', () => {
  describe('getNewsFeedMetadataValue', () => {
    const metadata = [
      {
        news_feed_item_metadata_key: 'description',
        news_feed_item_metadata_value: 'A description',
      },
      {
        news_feed_item_metadata_key: 'image_alt',
        news_feed_item_metadata_value: '',
      },
    ];

    it('returns the value of the key', () => {
      expect(getNewsFeedMetadataValue(metadata, 'description')).toBe('A description');
    });

    it.each(['image_alt', 'read_minutes'] as const)('returns undefined for the empty or missing key %s', (key) => {
      expect(getNewsFeedMetadataValue(metadata, key)).toBeUndefined();
    });

    it('returns undefined when there is no metadata', () => {
      expect(getNewsFeedMetadataValue(undefined, 'description')).toBeUndefined();
    });
  });

  describe('parseNewsFeedStringList on author names', () => {
    it('returns every author of a JSON array', () => {
      expect(parseNewsFeedStringList('["Jane Doe","John Doe"]')).toEqual(['Jane Doe', 'John Doe']);
    });

    it('ignores the blank names and the values that are not a name', () => {
      expect(parseNewsFeedStringList('["  Jane Doe ","",42,null,{"name":"x"}]')).toEqual(['Jane Doe']);
    });

    it.each([
      ['not a JSON', 'Jane Doe'],
      ['a truncated JSON', '["Jane'],
      ['a JSON object', '{"name":"Jane Doe"}'],
      ['a JSON string', '"Jane Doe"'],
      ['a JSON number', '42'],
      ['an empty string', ''],
      ['no value', undefined],
    ])('returns no author for %s', (_, raw) => {
      expect(parseNewsFeedStringList(raw)).toEqual([]);
    });
  });

  describe('parseNewsFeedReadMinutes', () => {
    it('returns the number of minutes', () => {
      expect(parseNewsFeedReadMinutes('7')).toBe(7);
    });

    it.each(['0', '-3', '7.5', 'seven', '', ' ', '7 min', undefined])('returns undefined for "%s"', (raw) => {
      expect(parseNewsFeedReadMinutes(raw)).toBeUndefined();
    });
  });

  describe('buildHubRedirectUrl', () => {
    it('adds the platform to the XTM Hub redirect, keeping the tracking of its path', () => {
      // Act
      const url = new URL(buildHubRedirectUrl('/redirect/blog/1?utm_medium=newsfeed', HUB_URL, 'platform-1') as string);

      // Assert
      expect(url.origin + url.pathname).toBe(`${HUB_URL}/redirect/blog/1`);
      expect(url.searchParams.get('utm_medium')).toBe('newsfeed');
      expect(url.searchParams.get('platform_id')).toBe('platform-1');
    });

    it.each([
      ['another host', 'https://evil.example/steal'],
      ['a protocol-relative path', '//evil.example/steal'],
      ['a javascript scheme', 'javascript:alert(1)'],
    ])('links nowhere for %s', (_, urlPath) => {
      expect(buildHubRedirectUrl(urlPath, HUB_URL, 'platform-1')).toBeNull();
    });

    it('links nowhere without a path', () => {
      expect(buildHubRedirectUrl(undefined, HUB_URL, 'platform-1')).toBeNull();
    });
  });

  describe('buildNewsFeedBlogSeeAllUrl', () => {
    it('targets the Filigran blog with the UTM of the news feed, the product as source, and no platform id', () => {
      // Act
      const url = new URL(buildNewsFeedBlogSeeAllUrl(HUB_URL));

      // Assert
      expect(url.origin + url.pathname).toBe('https://filigran.io/blog');
      expect(Object.fromEntries(url.searchParams)).toEqual({
        utm_source: 'openaev',
        utm_medium: 'newsfeed',
        utm_campaign: 'blog_posts',
        utm_content: 'see_all',
      });
    });

    it('targets the staging blog when the platform is linked to a staging XTM Hub', () => {
      expect(new URL(buildNewsFeedBlogSeeAllUrl('https://hub.staging.filigran.io')).origin).toBe('https://staging.filigran.io');
    });

    it.each([undefined, 'not an url'])('targets the production blog when the XTM Hub URL is %s', (hubUrl) => {
      expect(new URL(buildNewsFeedBlogSeeAllUrl(hubUrl)).origin).toBe('https://filigran.io');
    });
  });

  describe('parseNewsFeedStringList', () => {
    it.each([undefined, '', 'not json', '{"a":"b"}', '"3.260310.0"'])('returns nothing for %s', (rawList) => {
      expect(parseNewsFeedStringList(rawList)).toEqual([]);
    });

    it('keeps the non blank strings, trimmed', () => {
      expect(parseNewsFeedStringList('[" 3.260310.0 ",1,null,""]')).toEqual(['3.260310.0']);
    });
  });

  describe('groupNewsFeedReleases', () => {
    it('keeps the product releases and the GitHub releases none of them lists in the given order', () => {
      const grouped = groupNewsFeedReleases([
        github('3.260510.0', '2026-05-10T00:00:00Z'),
        product('spring', '2026-05-01T00:00:00Z', '["3.260420.0","3.260320.0"]'),
        github('3.260420.0', '2026-04-10T00:00:00Z'),
        github('3.260320.0', '2026-03-10T00:00:00Z'),
        github('3.260301.0', '2026-03-01T00:00:00Z'),
        product('winter', '2026-02-01T00:00:00Z', '["3.260210.0","3.260320.0"]'),
        github('3.260210.0', '2026-01-10T00:00:00Z'),
        github('3.251210.0', '2025-12-10T00:00:00Z'),
      ]);

      expect(ids(grouped)).toEqual([
        ['3.260510.0', []],
        ['spring', ['3.260420.0', '3.260320.0']],
        ['3.260301.0', []],
        ['winter', ['3.260210.0']],
        ['3.251210.0', []],
      ]);
    });

    it('leaves every GitHub release ungrouped without a product release', () => {
      const grouped = groupNewsFeedReleases([github('3.260310.0', '2026-03-10T00:00:00Z'), buildItem('bare', 'GITHUB_RELEASE', '2026-03-01T00:00:00Z')]);

      expect(ids(grouped)).toEqual([['3.260310.0', []], ['bare', []]]);
    });

    it('groups nothing under a product release with malformed or missing versions', () => {
      const grouped = groupNewsFeedReleases([
        product('broken', '2026-05-01T00:00:00Z', 'not json'),
        buildItem('empty', 'PRODUCT_RELEASE', '2026-04-01T00:00:00Z'),
        github('3.260310.0', '2026-03-10T00:00:00Z'),
      ]);

      expect(ids(grouped)).toEqual([['broken', []], ['empty', []], ['3.260310.0', []]]);
    });
  });

  describe('searchNewsFeedReleases', () => {
    const grouped = groupNewsFeedReleases([
      product('Spring', '2026-05-01T00:00:00Z', '["3.260420.0"]'),
      github('3.260420.0', '2026-04-10T00:00:00Z'),
      github('3.251210.0', '2025-12-10T00:00:00Z'),
    ]);

    it('keeps a matching product release with all its GitHub releases, whatever the case', () => {
      expect(ids(searchNewsFeedReleases(grouped, ' spring '))).toEqual([['Spring', ['3.260420.0']]]);
    });

    it('keeps a product release listing the searched version, even without its GitHub release', () => {
      const productOnly = groupNewsFeedReleases([product('Spring', '2026-05-01T00:00:00Z', '["3.260420.0"]')]);

      expect(ids(searchNewsFeedReleases(productOnly, '3.260420.0'))).toEqual([['Spring', []]]);
    });

    it('keeps everything with a blank search', () => {
      expect(searchNewsFeedReleases(grouped, ' ')).toEqual(grouped);
    });
  });
});
