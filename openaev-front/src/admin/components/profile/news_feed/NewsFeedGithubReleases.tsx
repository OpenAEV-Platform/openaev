import { Button, IconButton, SearchField, Text, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { CellTowerOutlined, OpenInNewOutlined } from '@mui/icons-material';
// fds:keep-mui the library has no Table yet; dressed to its spec by FDS_TABLE_SX
import { Table, TableBody, TableCell, TableHead, TableRow } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { Fragment, useState } from 'react';

import { FDS_TABLE_SX } from '../../../../components/common/fdsTableSpec';
import Empty from '../../../../components/Empty';
import { useFormatter } from '../../../../components/i18n';
import Loader from '../../../../components/Loader';
import SimpleError from '../../../../components/SimpleError';
import type { NewsFeedItemOutput } from '../../../../utils/api-types';
import useAuth from '../../../../utils/hooks/useAuth';
import { tint } from '../../../../utils/tint';
import {
  buildHubRedirectUrl,
  getNewsFeedMetadataValue,
  groupNewsFeedReleases,
  isNewsFeedProductRelease,
  NEWS_FEED_CATEGORIES,
  NEWS_FEED_GITHUB_RELEASES_URL,
  NEWS_FEED_METADATA_KEYS,
  NEWS_FEED_RELEASE_ICONS,
  searchNewsFeedReleases,
} from './newsFeedUtils';
import useNewsFeedItems from './useNewsFeedItems';

// Product releases and the GitHub releases they group share the list.
const MAX_RELEASES = 100;

interface ReleaseRowProps {
  release: NewsFeedItemOutput;
  /** The header row of a product release, over the GitHub releases it groups. */
  isProductRelease?: boolean;
  /** A GitHub release under its product release. */
  indented?: boolean;
}

const ReleaseRow = ({ release, isProductRelease = false, indented = false }: ReleaseRowProps) => {
  const theme = useTheme();
  const { t, fsd } = useFormatter();
  const { settings } = useAuth();
  // Every metadata is optional and comes from an external source: nothing is trusted.
  const version = getNewsFeedMetadataValue(release.news_feed_item_metadata, NEWS_FEED_METADATA_KEYS.PRODUCT_VERSION);
  const href = buildHubRedirectUrl(release.news_feed_item_url_path, settings.xtm_hub_url, settings.platform_id);
  const TypeIcon = NEWS_FEED_RELEASE_ICONS[isProductRelease ? 'PRODUCT_RELEASE' : 'GITHUB_RELEASE'];
  const openLabel = isProductRelease ? t('Open in XTM Hub') : t('Open on GitHub');

  return (
    <TableRow sx={isProductRelease ? { backgroundColor: tint(theme.palette.primary.main, 12) } : undefined}>
      <TableCell sx={indented ? { '&&&': { pl: 5 } } : undefined}>
        <span style={{
          display: 'flex',
          alignItems: 'center',
          gap: theme.spacing(1),
        }}
        >
          <TypeIcon fontSize="small" color="primary" />
          <Text variant={isProductRelease ? 'content-compact-bold' : 'content-compact'}>
            {isProductRelease ? t('Product release') : t('GitHub release')}
          </Text>
        </span>
      </TableCell>
      <TableCell style={{ overflowWrap: 'anywhere' }}>
        {isProductRelease ? release.news_feed_item_title : version ?? release.news_feed_item_title}
      </TableCell>
      <TableCell>{fsd(release.news_feed_item_creation_date)}</TableCell>
      <TableCell align="right">
        {href && (
          <Tooltip>
            <TooltipTrigger asChild>
              <IconButton
                asChild
                priority="tertiary"
                size="sm"
                aria-label={`${openLabel}: ${release.news_feed_item_title}`}
                icon={<OpenInNewOutlined fontSize="small" />}
              >
                <a href={href} target="_blank" rel="noopener noreferrer" />
              </IconButton>
            </TooltipTrigger>
            <TooltipContent>{openLabel}</TooltipContent>
          </Tooltip>
        )}
      </TableCell>
    </TableRow>
  );
};

/**
 * The releases XTM Hub provisioned for the user, newest first: each product release with its GitHub releases under it,
 * and the GitHub releases in none, with the link to all of them on GitHub.
 */
const NewsFeedGithubReleases = () => {
  const theme = useTheme();
  const { t } = useFormatter();
  const [search, setSearch] = useState('');
  const { items: releases, failed } = useNewsFeedItems(NEWS_FEED_CATEGORIES.GITHUB_RELEASE, MAX_RELEASES);

  let content;
  if (releases === null) {
    content = failed ? <SimpleError /> : <Loader variant="inElement" />;
  } else if (releases.length === 0) {
    content = <Empty message={t('No releases yet')} icon={CellTowerOutlined} />;
  } else {
    // Searched here rather than by the server, which would return rows without their product release.
    const entries = searchNewsFeedReleases(groupNewsFeedReleases(releases), search);
    const githubReleaseCount = entries.reduce((count, entry) => count + (isNewsFeedProductRelease(entry.release) ? entry.githubReleases.length : 1), 0);
    content = (
      <>
        <div style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: theme.spacing(2),
        }}
        >
          <SearchField
            aria-label={t('Search releases')}
            value={search}
            onChange={event => setSearch(event.target.value)}
            onClear={() => setSearch('')}
          />
          <Text variant="content-compact" className="text-default-secondary">
            {githubReleaseCount === 1 ? t('1 GitHub release') : t('{count} GitHub releases', { count: String(githubReleaseCount) })}
          </Text>
        </div>
        {entries.length === 0
          ? <Empty message={t('No releases match your search')} icon={CellTowerOutlined} />
          : (
              <div style={{ overflowX: 'auto' }}>
                <Table size="small" aria-label={t('Last releases')} sx={FDS_TABLE_SX}>
                  <TableHead>
                    <TableRow>
                      <TableCell>{t('Type')}</TableCell>
                      <TableCell>{t('Title')}</TableCell>
                      <TableCell>{t('Release date')}</TableCell>
                      <TableCell align="right">{t('Link')}</TableCell>
                    </TableRow>
                  </TableHead>
                  <TableBody>
                    {entries.map(({ release, githubReleases }) => (
                      <Fragment key={release.news_feed_item_id}>
                        <ReleaseRow release={release} isProductRelease={isNewsFeedProductRelease(release)} />
                        {githubReleases.map(githubRelease => <ReleaseRow key={githubRelease.news_feed_item_id} release={githubRelease} indented />)}
                      </Fragment>
                    ))}
                  </TableBody>
                </Table>
              </div>
            )}
      </>
    );
  }

  return (
    <div style={{
      display: 'flex',
      flexDirection: 'column',
      gap: theme.spacing(3),
      paddingBottom: theme.spacing(3),
    }}
    >
      {content}
      <div style={{
        display: 'flex',
        justifyContent: 'flex-end',
      }}
      >
        <Button asChild priority="secondary">
          <a href={NEWS_FEED_GITHUB_RELEASES_URL} target="_blank" rel="noopener noreferrer">
            {t('See all GitHub releases')}
            <OpenInNewOutlined fontSize="small" />
          </a>
        </Button>
      </div>
    </div>
  );
};

export default NewsFeedGithubReleases;
