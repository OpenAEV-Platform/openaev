import { Button, IconButton, SearchField, Text, Tooltip, TooltipContent, TooltipTrigger } from '@filigran/design-system';
import { OpenInNewOutlined, RouteOutlined } from '@mui/icons-material';
// fds:keep-mui the library has no Table yet; dressed to its spec by FDS_TABLE_SX
import { Table, TableBody, TableCell, TableHead, TableRow } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { useState } from 'react';

import OverflowChips from '../../../../components/common/chips/OverflowChips';
import { FDS_TABLE_SX } from '../../../../components/common/fdsTableSpec';
import Empty from '../../../../components/Empty';
import { useFormatter } from '../../../../components/i18n';
import Loader from '../../../../components/Loader';
import SimpleError from '../../../../components/SimpleError';
import { XTM_HUB_DEFAULT_URL } from '../../../../utils/Environment';
import useAuth from '../../../../utils/hooks/useAuth';
import buildHubServiceUrl from '../../../../utils/hub-redirect-url';
import { buildConfiguredHubUrl, NEWS_FEED_CATEGORIES, NEWS_FEED_SCENARIO_TYPE } from './newsFeedUtils';
import useMarkNewsFeedItemsRead from './useMarkNewsFeedItemsRead';
import useNewsFeedItems from './useNewsFeedItems';

interface Props {
  /** Changes on each visit of the page: the scenarios are marked read again then. */
  visitKey: string;
}

// The latest scenarios shown, as the releases: XTM Hub provisions the latest items only.
const MAX_SCENARIOS = 100;

/** The scenarios XTM Hub provisioned for the user, newest first, each with its link to the XTM Hub page. */
const NewsFeedScenarios = ({ visitKey }: Props) => {
  const theme = useTheme();
  const { t, fsd } = useFormatter();
  const { settings } = useAuth();
  const [search, setSearch] = useState('');
  // The scenarios are the resources of the news feed: the category gathers every type but the blogposts and releases.
  const { items, failed } = useNewsFeedItems(NEWS_FEED_CATEGORIES.RESOURCE, MAX_SCENARIOS);
  // Marked read once the list has loaded, so that the top bar counter goes back to 0 only when they were shown.
  useMarkNewsFeedItemsRead(items !== null, visitKey, [NEWS_FEED_CATEGORIES.RESOURCE]);
  const scenarios = items?.filter(item => item.news_feed_item_type === NEWS_FEED_SCENARIO_TYPE) ?? null;

  // The scenario library of XTM Hub, the same link as "Import from Hub" on the scenarios page.
  const libraryUrl = buildHubServiceUrl('openaev_scenarios', settings.xtm_hub_url || XTM_HUB_DEFAULT_URL, settings.platform_id);

  let content;
  if (scenarios === null) {
    content = failed ? <SimpleError /> : <Loader variant="inElement" />;
  } else if (scenarios.length === 0) {
    content = <Empty message={t('No news feed items')} icon={RouteOutlined} />;
  } else {
    // Searched here by title, over the scenarios already loaded.
    const query = search.trim().toLowerCase();
    const matching = query.length === 0
      ? scenarios
      : scenarios.filter(scenario => scenario.news_feed_item_title.toLowerCase().includes(query));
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
            aria-label={t('Search scenarios')}
            value={search}
            onChange={event => setSearch(event.target.value)}
            onClear={() => setSearch('')}
          />
          <Text variant="content-compact" className="text-default-secondary">
            {matching.length === 1 ? t('1 scenario') : t('{count} scenarios', { count: String(matching.length) })}
          </Text>
        </div>
        {matching.length === 0
          ? <Empty message={t('No scenarios match your search')} icon={RouteOutlined} />
          : (
              <div style={{ overflowX: 'auto' }}>
                <Table size="small" aria-label={t('Scenarios')} sx={FDS_TABLE_SX}>
                  <TableHead>
                    <TableRow>
                      <TableCell>{t('Type')}</TableCell>
                      <TableCell>{t('Title')}</TableCell>
                      <TableCell>{t('Creation date')}</TableCell>
                      <TableCell>{t('Tags')}</TableCell>
                      <TableCell align="right">{t('Link')}</TableCell>
                    </TableRow>
                  </TableHead>
                  <TableBody>
                    {matching.map((scenario) => {
                      const hubUrl = buildConfiguredHubUrl(scenario.news_feed_item_url_path, settings.xtm_hub_url);
                      const tags = scenario.news_feed_item_tags.filter(tag => tag.length > 0);
                      return (
                        <TableRow key={scenario.news_feed_item_id}>
                          <TableCell>
                            <span style={{
                              display: 'flex',
                              alignItems: 'center',
                              gap: theme.spacing(1),
                            }}
                            >
                              <RouteOutlined fontSize="small" color="primary" />
                              <Text variant="content-compact">{t('Scenario library')}</Text>
                            </span>
                          </TableCell>
                          <TableCell style={{ overflowWrap: 'anywhere' }}>{scenario.news_feed_item_title}</TableCell>
                          <TableCell>{fsd(scenario.news_feed_item_creation_date)}</TableCell>
                          <TableCell>{tags.length > 0 ? <OverflowChips labels={tags} /> : '-'}</TableCell>
                          <TableCell align="right">
                            {hubUrl && (
                              <Tooltip>
                                <TooltipTrigger asChild>
                                  <IconButton
                                    asChild
                                    priority="tertiary"
                                    size="sm"
                                    aria-label={`${t('Open in XTM Hub')}: ${scenario.news_feed_item_title}`}
                                    icon={<OpenInNewOutlined fontSize="small" />}
                                  >
                                    <a href={hubUrl} target="_blank" rel="noopener noreferrer" />
                                  </IconButton>
                                </TooltipTrigger>
                                <TooltipContent>{t('Open in XTM Hub')}</TooltipContent>
                              </Tooltip>
                            )}
                          </TableCell>
                        </TableRow>
                      );
                    })}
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
          <a href={libraryUrl} target="_blank" rel="noopener noreferrer">
            {t('See all scenarios')}
            <OpenInNewOutlined fontSize="small" />
          </a>
        </Button>
      </div>
    </div>
  );
};

export default NewsFeedScenarios;
