import { Button, Chip } from '@filigran/design-system';
import { DevicesOtherOutlined, GppGoodOutlined, TrackChangesOutlined } from '@mui/icons-material';
import { Alert, AlertTitle, Box, Typography } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { Binoculars, SelectGroup } from 'mdi-material-ui';
import { useCallback, useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';

import { type AsmCoverageResult, coverAsmFindingsOnAsset } from '../../../../actions/asm/asm-coverage-actions';
import { searchAsmFindingsOnAsset } from '../../../../actions/asm/asm-finding-actions';
import { fetchAssetOverview, searchInjectsForAsset } from '../../../../actions/assets/endpoint-actions';
import { searchFindingsOnEndpoint } from '../../../../actions/findings/finding-actions';
import { type UserHelper } from '../../../../actions/helper';
import { fetchPlayers } from '../../../../actions/users/User';
import Breadcrumbs from '../../../../components/Breadcrumbs';
import chipLinkClassName from '../../../../components/common/chips/chipLink';
import { DetailHero, DetailSections, Field, HeroStat, InformationGrid, SectionBlock } from '../../../../components/common/detail/EntityDetailCommon';
import EndpointArchFragment from '../../../../components/common/list/fragments/EndpointArchFragment';
import { initSorting, type Page } from '../../../../components/common/queryable/Page';
import { buildSearchPagination } from '../../../../components/common/queryable/QueryableUtils';
import { useQueryableWithLocalStorage } from '../../../../components/common/queryable/useQueryableWithLocalStorage';
import Tabs from '../../../../components/common/tabs/Tabs';
import useRoutedTabs from '../../../../components/common/tabs/useRoutedTabs';
import ExpandableMarkdown from '../../../../components/ExpandableMarkdown';
import { useFormatter } from '../../../../components/i18n';
import ItemCriticality from '../../../../components/ItemCriticality';
import ItemMarkings from '../../../../components/ItemMarkings';
import ItemTags from '../../../../components/ItemTags';
import Loader from '../../../../components/Loader';
import PlatformIcon from '../../../../components/PlatformIcon';
import XtmCounterpartsEmblem from '../../../../components/xtm/XtmCounterpartsEmblem';
import { useHelper } from '../../../../store';
import {
  type EndpointOverviewOutput,
  type InjectResultOutput,
  type SearchPaginationInput,
} from '../../../../utils/api-types';
import { useAppDispatch } from '../../../../utils/hooks';
import useDataLoader from '../../../../utils/hooks/useDataLoader';
import useExplorationGraph from '../../../../utils/hooks/useExplorationGraph';
import useSearchTotal from '../../../../utils/hooks/useSearchTotal';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import { emptyFilled, formatIp, formatMacAddress } from '../../../../utils/String';
import { isFeatureEnabled } from '../../../../utils/utils';
import InjectResultList from '../../atomic_testings/InjectResultList';
import injectResultDetailPath from '../../atomic_testings/injectResultUtils';
import FindingList from '../../findings/FindingList';
import EntityGraph from '../../graph/EntityGraph';
import ExploreInGraphButton from '../../graph/ExploreInGraphButton';
import EntityReportsPanel from '../../reporting/EntityReportsPanel';
import AsmFindingList from '../asm/AsmFindingList';
import { humanizeEnum } from '../asset-categories';
import AssetCategoryIcon from '../AssetCategoryIcon';
import AssetPopover, { type AssetPopoverProps } from '../endpoints/AssetPopover';
import AgentList from '../endpoints/endpoint/AgentList';
import ExpectationList from '../ExpectationList';
import PostureScore from '../PostureScore';
import InjectsPlayedOverTimeChart from '../statistics/InjectsPlayedOverTimeChart';
import PostureScoreOverTimeChart from '../statistics/PostureScoreOverTimeChart';
import useExpectationPosture from '../useExpectationPosture';
import AssetLinks from './AssetLinks';

// The backend's EndpointOverviewOutput now also carries the AI target connection metadata and the
// asset's markings; until the API types are regenerated (needs a backend restart) they are
// declared here so the page can render them. Regenerating later makes these redundant but
// harmless.
type AssetOverview = EndpointOverviewOutput & {
  ai_target_provider?: string;
  ai_target_modality?: string;
  ai_target_endpoint?: string;
  ai_target_model?: string;
  ai_target_system_prompt?: string;
  asset_markings?: string[];
  asset_external_reference?: string;
  asset_last_seen_source?: string;
};

const AssetDetail = () => {
  const theme = useTheme();
  const { t } = useFormatter();
  const navigate = useNavigate();
  const dispatch = useAppDispatch();
  // The generic detail page is mounted on two routes for back-compatibility (details/:assetId and
  // the legacy endpoints/:endpointId), so resolve the id from whichever param is present.
  const { assetId, endpointId } = useParams() as {
    assetId?: string;
    endpointId?: string;
  };
  const id = assetId ?? endpointId ?? '';

  const [asset, setAsset] = useState<AssetOverview | null>(null);
  const [loading, setLoading] = useState(true);
  const ability = useAbility();

  const loadAsset = useCallback(() => {
    setLoading(true);
    fetchAssetOverview(id)
      .then((result: { data: AssetOverview }) => setAsset(result.data))
      .catch(() => setAsset(null))
      .finally(() => setLoading(false));
  }, [id]);

  useEffect(() => {
    loadAsset();
  }, [loadAsset]);

  // The coverage creates a scenario: same capability as the scenario creation (Scenarios.tsx).
  const canCoverAsmFindings = ability.can(ACTIONS.MANAGE, SUBJECTS.ASSESSMENT);
  const [covering, setCovering] = useState(false);
  const handleCoverAsmFindings = () => {
    setCovering(true);
    dispatch(coverAsmFindingsOnAsset(id))
      .then((response: AsmCoverageResult) => {
        const scenarioId = response.result?.asm_coverage_request_output_scenario;
        if (scenarioId) {
          navigate(`/admin/scenarios/${scenarioId}`);
        }
      })
      .finally(() => setCovering(false));
  };

  const markingEnabled = isFeatureEnabled('MARKING');

  // Resolve the linked person (identity assets) to a readable name.
  const { usersMap } = useHelper((helper: UserHelper) => ({ usersMap: helper.getUsersMap() }));
  useDataLoader(() => {
    if (asset?.asset_linked_person) {
      dispatch(fetchPlayers());
    }
  }, [asset?.asset_linked_person]);
  const linkedPerson = asset?.asset_linked_person ? usersMap?.[asset.asset_linked_person] : undefined;
  const linkedPersonName = linkedPerson
    ? ([linkedPerson.user_firstname, linkedPerson.user_lastname].filter(Boolean).join(' ').trim() || linkedPerson.user_email)
    : asset?.asset_linked_person;

  // Injects played: every inject that concerned this asset (atomic testings and simulation
  // injects; targeted directly, through an asset group - static or dynamic - or evidenced by the
  // expectations persisted at execution time). Same scope as the posture score, so the counter,
  // the list and the expectation KPIs stay consistent.
  const { queryableHelpers: injectsHelpers, searchPaginationInput: injectsInput } = useQueryableWithLocalStorage(
    'asset-injects',
    buildSearchPagination({ sorts: initSorting('inject_updated_at', 'DESC') }),
  );
  const fetchInjectsPlayed = useCallback((input: SearchPaginationInput): Promise<{ data: Page<InjectResultOutput> }> => {
    return searchInjectsForAsset(id, input) as Promise<{ data: Page<InjectResultOutput> }>;
  }, [id]);

  // Headline hero counts: size-1 probes of the same searches feeding the lists
  // below, plus the expectation posture aggregated by the dashboard engine.
  const findingsTotal = useSearchTotal(useCallback(
    (input: SearchPaginationInput) => searchFindingsOnEndpoint(id, input),
    [id],
  ));
  const asmFindingsTotal = useSearchTotal(useCallback(
    (input: SearchPaginationInput) => searchAsmFindingsOnAsset(id, input),
    [id],
  ));
  const injectsTotal = useSearchTotal(fetchInjectsPlayed);
  const posture = useExpectationPosture('base_asset_side', id);

  // Overview keeps the current detail sections; Statistics adds the over-time
  // charts without eating vertical space on the main tab. Tabs are routed
  // (/admin/assets/:id[/statistics]) so they can be deep-linked like the
  // atomic testing and scenario tabs.
  // The Graph tab and the asset links belong to the exploration graph preview feature (off by default).
  const graphEnabled = useExplorationGraph();
  const { currentTab, handleChangeTab } = useRoutedTabs(graphEnabled ? ['overview', 'graph', 'statistics'] : ['overview', 'statistics'], 'overview');

  if (loading && !asset) {
    return <Loader />;
  }
  if (!asset) {
    return (
      <Alert severity="warning">
        <AlertTitle>{t('Warning')}</AlertTitle>
        {t('Asset is currently unavailable or you do not have sufficient permissions to access it.')}
      </Alert>
    );
  }

  const isAiTarget = asset.asset_category === 'AI_TARGET';
  // The XTM One and OpenCTI counterparts are matched on a real identifier: the hostname (an OpenCTI
  // System or Hostname, an XTM One inventory hostname or FQDN), else the first IP or MAC address.
  const counterpartKey = asset.asset_hostname
    || asset.asset_ips?.[0]
    || asset.asset_mac_addresses?.[0]
    || null;

  let internetFacingLabel = '-';
  if (asset.asset_internet_facing != null) {
    internetFacingLabel = asset.asset_internet_facing ? t('Yes') : t('No');
  }

  // Value-driven field visibility keeps each asset kind showing only its relevant data.
  const hasNetwork = !!(asset.asset_hostname || asset.asset_seen_ip || asset.endpoint_platform
    || asset.endpoint_arch || (asset.asset_ips && asset.asset_ips.length) || (asset.asset_mac_addresses && asset.asset_mac_addresses.length));
  const hasCloud = !!asset.asset_cloud_provider;
  const hasAgents = !!(asset.asset_agents && asset.asset_agents.length > 0);
  // Only host-like categories can carry an OpenAEV agent (same taxonomy split
  // as TargetIcon's OS_PLATFORM_CATEGORIES). Agentless kinds (AI target, web
  // application, cloud resource, identity, ...) hide the Agents hero stat
  // entirely - a permanent 0 there is just noise. No category means legacy
  // endpoint data, which is host-like; and if agents somehow exist, show them.
  const supportsAgents = !asset.asset_category
    || asset.asset_category === 'HOST'
    || asset.asset_category === 'MOBILE_DEVICE'
    || hasAgents;

  return (
    <Box sx={{
      display: 'flex',
      flexDirection: 'column',
      gap: 2,
    }}
    >
      <Breadcrumbs
        variant="object"
        elements={[
          {
            label: t('Assets'),
            link: '/admin/assets',
          },
          {
            label: asset.asset_name,
            current: true,
          },
        ]}
      />

      {/* Hero */}
      <DetailHero
        iconNode={<AssetCategoryIcon category={asset.asset_category} color="primary" />}
        title={asset.asset_name}
        action={(
          <>
            {/* Creates a scenario covering the asset's ASM findings, then opens it. */}
            {canCoverAsmFindings && (
              <Button
                type="button"
                priority="primary"
                startIcon={<GppGoodOutlined fontSize="small" />}
                disabled={covering || !asmFindingsTotal}
                onClick={handleCoverAsmFindings}
              >
                {t('Validate ASM findings')}
              </Button>
            )}
            {/* The single XTM One emblem comes first, leftmost, before the page's own actions; its
                surface lists XTM One, OpenCTI and OpenCRQ. An asset imported from one of them is
                found from its source link first (rule 5); OpenCRQ keys its supporting assets by
                hostname only. */}
            {!isAiTarget && (
              <XtmCounterpartsEmblem
                kind="assets"
                objectKey={counterpartKey}
                openCrqKey={asset.asset_hostname ?? null}
                sourceUrl={asset.asset_external_reference}
              />
            )}
            <ExploreInGraphButton type="ASSET" entityId={id} />
            {/* Entity-scoped reports - self-hides without the reporting
                access capability. */}
            <EntityReportsPanel
              contextType="ENDPOINT"
              contextId={id}
              entityName={asset.asset_name}
            />
            <AssetPopover
              endpoint={asset as AssetPopoverProps['endpoint']}
              agentless={!hasAgents}
              onUpdate={() => loadAsset()}
              onDelete={() => navigate('/admin/assets')}
            />
          </>
        )}
        stats={(
          <>
            {supportsAgents && (
              <HeroStat icon={DevicesOtherOutlined} label={t('Agents')} value={asset.asset_agents?.length ?? 0} color={theme.palette.success.main} />
            )}
            <HeroStat icon={Binoculars} label={t('Findings')} value={findingsTotal ?? '-'} color={theme.palette.primary.main} />
            <HeroStat icon={TrackChangesOutlined} label={t('Injects played')} value={injectsTotal ?? '-'} color={theme.palette.warning.main} />
            <HeroStat icon={TrackChangesOutlined} label={t('Expectations tested')} value={posture.loading ? '-' : posture.tested} />
            <PostureScore
              scope="asset"
              success={posture.success}
              failed={posture.failed}
              breakdown={posture.breakdown}
              loading={posture.loading}
            />
          </>
        )}
      />

      <Tabs
        entries={[
          {
            key: 'overview',
            label: t('Overview'),
          },
          ...(graphEnabled
            ? [{
                key: 'graph',
                label: t('Graph'),
              }]
            : []),
          {
            key: 'statistics',
            label: t('Statistics'),
          },
        ]}
        currentTab={currentTab}
        onChange={handleChangeTab}
      />

      {graphEnabled && currentTab === 'graph' && <EntityGraph type="ASSET" entityId={id} variant="embedded" />}

      {currentTab === 'statistics' && (
        // Two simple 50/50 time series: the posture-score evolution (same
        // formula as the hero gauge) and the injects-played activity.
        <DetailSections>
          <SectionBlock title={t('Posture score over time')}>
            <PostureScoreOverTimeChart scopeField="base_asset_side" entityId={id} height={280} />
          </SectionBlock>
          <SectionBlock title={t('Injects played over time')}>
            <InjectsPlayedOverTimeChart scopeField="base_assets_side" entityId={id} height={280} />
          </SectionBlock>
        </DetailSections>
      )}

      {currentTab === 'overview' && (
        <>
          {/* Information + the asset-kind-specific card + asset groups side by side for a
          compact, grid-based overview (Network / Cloud / AI target as the second column).
          For the standard host layout (information + network + groups) the row uses an
          explicit 40/40/20 split: the groups column only carries chips and does not need
          an equal share. Other asset kinds keep the adaptive equal columns. */}
          <DetailSections columns={!isAiTarget && hasNetwork && !hasCloud ? '2fr 2fr 1fr' : undefined}>
            <InformationGrid title={t('Asset Information')}>
              <Field label={t('Description')}>
                {asset.asset_description
                  ? <ExpandableMarkdown source={asset.asset_description} limit={300} />
                  : '-'}
              </Field>
              <Field label={t('Category')}>
                <Box sx={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 1,
                }}
                >
                  <AssetCategoryIcon category={asset.asset_category} fontSize="small" />
                  <span>
                    {asset.asset_category ? t(humanizeEnum(asset.asset_category)) : '-'}
                    {asset.asset_subcategory ? ` / ${t(humanizeEnum(asset.asset_subcategory))}` : ''}
                  </span>
                </Box>
              </Field>
              <Field label={t('Criticality')}>
                <ItemCriticality criticality={asset.asset_criticality} />
              </Field>
              <Field label={t('Internet-facing')}>
                <Typography variant="body2">{internetFacingLabel}</Typography>
              </Field>
              {asset.asset_url && (
                <Field label={t('URL')}><Typography variant="body2">{asset.asset_url}</Typography></Field>
              )}
              {asset.asset_linked_person && (
                <Field label={t('Person')}><Typography variant="body2">{emptyFilled(linkedPersonName)}</Typography></Field>
              )}
              <Field label={t('Tags')}>
                <ItemTags variant="list" tags={asset.asset_tags} />
              </Field>
              {markingEnabled && (
                <Field label={t('Markings')}>
                  <ItemMarkings markingIds={asset.asset_markings} />
                </Field>
              )}
            </InformationGrid>

            {isAiTarget && (
              <InformationGrid title={t('AI target connection')}>
                <Field label={t('Provider')}><Typography variant="body2">{emptyFilled(asset.ai_target_provider)}</Typography></Field>
                <Field label={t('Modality')}><Typography variant="body2">{emptyFilled(asset.ai_target_modality)}</Typography></Field>
                <Field label={t('Model')}><Typography variant="body2">{emptyFilled(asset.ai_target_model)}</Typography></Field>
                <Field label={t('Endpoint URL')}><Typography variant="body2">{emptyFilled(asset.ai_target_endpoint)}</Typography></Field>
                {asset.ai_target_system_prompt && (
                  <Field label={t('System prompt')}><ExpandableMarkdown source={asset.ai_target_system_prompt} limit={300} /></Field>
                )}
              </InformationGrid>
            )}

            {hasCloud && (
              <InformationGrid title={t('Cloud')}>
                <Field label={t('Cloud provider')}><Typography variant="body2">{asset.asset_cloud_provider ? t(humanizeEnum(asset.asset_cloud_provider)) : '-'}</Typography></Field>
                <Field label={t('Native type')}><Typography variant="body2">{emptyFilled(asset.asset_cloud_native_type)}</Typography></Field>
                <Field label={t('Region')}><Typography variant="body2">{emptyFilled(asset.asset_cloud_region)}</Typography></Field>
              </InformationGrid>
            )}

            {!isAiTarget && hasNetwork && (
              <InformationGrid title={t('Network')}>
                <Field label={t('Hostname')}><Typography variant="body2">{emptyFilled(asset.asset_hostname)}</Typography></Field>
                <Field label={t('Seen IP address')}><Typography variant="body2">{emptyFilled(asset.asset_seen_ip)}</Typography></Field>
                {asset.endpoint_platform && (
                  <Field label={t('Platform')}>
                    <Box sx={{
                      display: 'flex',
                      alignItems: 'center',
                    }}
                    >
                      <PlatformIcon platform={asset.endpoint_platform} width={20} marginRight={theme.spacing(2)} />
                  &nbsp;
                      {asset.endpoint_platform}
                    </Box>
                  </Field>
                )}
                {asset.endpoint_arch && (
                  <Field label={t('Architecture')}><EndpointArchFragment arch={asset.endpoint_arch} /></Field>
                )}
                {asset.asset_ips && asset.asset_ips.length > 0 && (
                  <Field label={t('IP Addresses')}>
                    <Box sx={{
                      maxHeight: theme.spacing(20),
                      overflowY: 'auto',
                    }}
                    >
                      {asset.asset_ips.map((ip: string) => (
                        <Typography key={ip} variant="body2" noWrap>{formatIp(ip)}</Typography>
                      ))}
                    </Box>
                  </Field>
                )}
                {asset.asset_mac_addresses && asset.asset_mac_addresses.length > 0 && (
                  <Field label={t('MAC Addresses')}>
                    <Box sx={{
                      maxHeight: theme.spacing(20),
                      overflowY: 'auto',
                    }}
                    >
                      {asset.asset_mac_addresses.map((mac: string) => (
                        <Typography key={mac} variant="body2" noWrap>{formatMacAddress(mac)}</Typography>
                      ))}
                    </Box>
                  </Field>
                )}
              </InformationGrid>
            )}

            {/* Groups the asset belongs to, whether by static membership or by matching a
            dynamic group filter (the backend resolves both). Chips link to the group page. */}
            <SectionBlock title={t('Asset groups')}>
              {asset.asset_asset_groups && asset.asset_asset_groups.length > 0
                ? (
                    <Box sx={{
                      display: 'flex',
                      flexWrap: 'wrap',
                      gap: 1,
                      alignContent: 'start',
                    }}
                    >
                      {asset.asset_asset_groups.map(assetGroup => (
                        <Link
                          key={assetGroup.asset_group_id}
                          to={`/admin/asset_groups/${assetGroup.asset_group_id}`}
                          className={chipLinkClassName}
                        >
                          <Chip
                            startIcon={<SelectGroup fontSize="small" />}
                            label={assetGroup.asset_group_name}
                          />
                        </Link>
                      ))}
                    </Box>
                  )
                : (
                    <Typography
                      variant="body2"
                      sx={{ color: 'text.secondary' }}
                    >
                      {t('No asset group')}
                    </Typography>
                  )}
            </SectionBlock>
          </DetailSections>

          {/* Asset-to-asset links (hosts, uses, logged on...), both directions, read-only and
              compact; edited in the Manage links drawer only. The graph lives in the Graph tab. */}
          {graphEnabled && (
            <AssetLinks
              assetId={id}
              assetName={asset.asset_name}
              canManage={ability.can(ACTIONS.MANAGE, SUBJECTS.ASSETS)}
            />
          )}

          {hasAgents && (
            <SectionBlock title={t('Agents')}>
              <AgentList agents={asset.asset_agents} />
            </SectionBlock>
          )}

          {/* Step 2/6 mock: findings reported by Attack Surface Management sources for this asset. */}
          <SectionBlock title={t('ASM findings')}>
            <AsmFindingList assetId={id} />
          </SectionBlock>

          <SectionBlock title={t('Findings')}>
            <FindingList
              filterLocalStorageKey="endpoint-findings"
              searchFindings={(input: SearchPaginationInput) => searchFindingsOnEndpoint(id, input)}
              contextId={id}
            />
          </SectionBlock>

          <SectionBlock title={t('Expectations')}>
            {/* Every expectation evaluated against this asset - same scope as
                the posture score and the hero counter, so the KPIs and the
                list stay consistent. */}
            <ExpectationList
              filterLocalStorageKey="asset-expectations"
              scopeField="base_asset_side"
              entityId={id}
            />
          </SectionBlock>

          <SectionBlock title={t('Injects played')}>
            <InjectResultList
              fetchInjects={fetchInjectsPlayed}
              goTo={injectResultDetailPath}
              queryableHelpers={injectsHelpers}
              searchPaginationInput={injectsInput}
              contextId={id}
            />
          </SectionBlock>
        </>
      )}
    </Box>
  );
};

export default AssetDetail;
