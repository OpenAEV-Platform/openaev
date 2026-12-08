import { Chip } from '@filigran/design-system';
import { GroupsOutlined, PersonOutlined, TrackChangesOutlined } from '@mui/icons-material';
import { Box, List, ListItem, ListItemButton, ListItemIcon, ListItemText } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { Binoculars } from 'mdi-material-ui';
import { useCallback, useMemo } from 'react';
import { Link, useNavigate, useParams } from 'react-router';

import { searchFindings } from '../../../../actions/findings/finding-actions';
import { type OrganizationHelper, type UserHelper } from '../../../../actions/helper';
import { fetchOrganizations } from '../../../../actions/Organization';
import { searchInjectsForPlayer } from '../../../../actions/players/player-actions';
import { type TagHelper } from '../../../../actions/tags/tag-helper';
import { fetchTeams } from '../../../../actions/teams/team-actions';
import { type TeamsHelper } from '../../../../actions/teams/team-helper';
import { fetchPlayers } from '../../../../actions/users/User';
import Breadcrumbs from '../../../../components/Breadcrumbs';
import { DetailHero, DetailSections, Field, HeroStat, InformationGrid, Section, SectionBlock } from '../../../../components/common/detail/EntityDetailCommon';
import { generateFilterId } from '../../../../components/common/queryable/filter/FilterUtils';
import { initSorting, type Page } from '../../../../components/common/queryable/Page';
import { buildSearchPagination } from '../../../../components/common/queryable/QueryableUtils';
import { useQueryableWithLocalStorage } from '../../../../components/common/queryable/useQueryableWithLocalStorage';
import Tabs from '../../../../components/common/tabs/Tabs';
import useRoutedTabs from '../../../../components/common/tabs/useRoutedTabs';
import Empty from '../../../../components/Empty';
import { useFormatter } from '../../../../components/i18n';
import ItemTags from '../../../../components/ItemTags';
import Loader from '../../../../components/Loader';
import { ORGANIZATION_BASE_URL, PERSON_BASE_URL, TEAM_BASE_URL } from '../../../../constants/BaseUrls';
import { useHelper } from '../../../../store';
import {
  type Filter,
  type InjectResultOutput,
  type SearchPaginationInput,
  type Team,
} from '../../../../utils/api-types';
import { useAppDispatch } from '../../../../utils/hooks';
import useDataLoader from '../../../../utils/hooks/useDataLoader';
import useSearchTotal from '../../../../utils/hooks/useSearchTotal';
import { useAbility } from '../../../../utils/permissions/permissionsContext';
import { ACTIONS, SUBJECTS } from '../../../../utils/permissions/types';
import { emptyFilled } from '../../../../utils/String';
import InjectResultList from '../../atomic_testings/InjectResultList';
import injectResultDetailPath from '../../atomic_testings/injectResultUtils';
import FindingList from '../../findings/FindingList';
import EntityGraph from '../../graph/EntityGraph';
import ExploreInGraphButton from '../../graph/ExploreInGraphButton';
import EntityReportsPanel from '../../reporting/EntityReportsPanel';
import PlayerPopover from '../players/PlayerPopover';

// Adds a scoped filter to a search input without mutating the caller's group.
const withFilter = (input: SearchPaginationInput, key: string, values: string[]): SearchPaginationInput => {
  const filter: Filter = {
    id: generateFilterId(),
    key,
    mode: 'or',
    operator: 'contains',
    values,
  };
  return {
    ...input,
    filterGroup: {
      mode: input.filterGroup?.mode ?? 'and',
      filters: [...(input.filterGroup?.filters ?? []), filter],
    },
  };
};

// Routed tabs (/admin/persons/:id[/graph]): the Graph tab of #9447 sits beside the overview.
// The Graph tab reads the graph routes, which need READ on assets (ACCESS_ASSETS).
const PERSON_TABS = ['overview', 'graph'];
const PERSON_TABS_WITHOUT_GRAPH = ['overview'];

// Business-side person (player) overview: identity, organization + teams
// pivots, the injects the person played (through their teams) and the findings
// linked to them. Compact and grid-based, mirroring the asset overview.
const PersonDetail = () => {
  const { t } = useFormatter();
  const theme = useTheme();
  const navigate = useNavigate();
  const dispatch = useAppDispatch();
  const { userId } = useParams() as { userId: string };
  const ability = useAbility();
  const canAccessAssets = ability.can(ACTIONS.ACCESS, SUBJECTS.ASSETS);
  const { currentTab, handleChangeTab } = useRoutedTabs(canAccessAssets ? PERSON_TABS : PERSON_TABS_WITHOUT_GRAPH, 'overview');

  const { usersMap, teamsMap, organizationsMap } = useHelper((helper: UserHelper & TeamsHelper & OrganizationHelper & TagHelper) => ({
    usersMap: helper.getUsersMap(),
    teamsMap: helper.getTeamsMap(),
    organizationsMap: helper.getOrganizationsMap(),
  }));

  useDataLoader(() => {
    dispatch(fetchPlayers());
    dispatch(fetchTeams());
    dispatch(fetchOrganizations());
  });

  const user = usersMap[userId];

  // Derive team membership from the teams list (team_users) rather than
  // user.user_teams: this page loads the person from GET /api/players, whose
  // RawPlayer projection does not carry user_teams, so that field is undefined
  // after a reload and every team-based stat would collapse to 0.
  const teams = useMemo(
    () => (Object.values(teamsMap) as Team[])
      .filter((team: Team) => (team.team_users ?? []).includes(userId))
      .sort((a: Team, b: Team) => (a.team_name ?? '').localeCompare(b.team_name ?? '')),
    [teamsMap, userId],
  );
  const { queryableHelpers: injectsHelpers, searchPaginationInput: injectsInput } = useQueryableWithLocalStorage(
    'person-injects',
    buildSearchPagination({ sorts: initSorting('inject_updated_at', 'DESC') }),
  );
  // Injects played: every inject (atomic testing or simulation inject) that
  // concerns this person - targeted through one of their teams or evidenced by
  // the player-level expectations persisted at execution time. Resolved
  // server-side, so no need to load every team of the platform to build the scope.
  const fetchInjectsPlayed = useCallback(
    (input: SearchPaginationInput): Promise<{ data: Page<InjectResultOutput> }> =>
      searchInjectsForPlayer(userId, input) as Promise<{ data: Page<InjectResultOutput> }>,
    [userId],
  );

  // Headline hero counts: size-1 probes of the same searches feeding the lists below.
  const injectsTotal = useSearchTotal(useCallback(
    (input: SearchPaginationInput) => searchInjectsForPlayer(userId, input),
    [userId],
  ));
  const findingsTotal = useSearchTotal(useCallback(
    (input: SearchPaginationInput) => searchFindings(withFilter(input, 'finding_users', [userId])),
    [userId],
  ));

  if (!user) {
    return <Loader />;
  }

  const fullName = [user.user_firstname, user.user_lastname].filter(Boolean).join(' ').trim();
  const displayName = fullName || user.user_email;
  const organizationName = user.user_organization ? organizationsMap[user.user_organization]?.organization_name : undefined;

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
            label: t('Persons'),
            link: PERSON_BASE_URL,
          },
          {
            label: displayName,
            current: true,
          },
        ]}
      />

      <DetailHero
        icon={PersonOutlined}
        title={displayName}
        chips={(
          <>
            {organizationName && <Chip label={organizationName} />}
            {user.user_admin && <Chip label={t('Administrator')} severity="info" />}
          </>
        )}
        action={(
          <>
            <ExploreInGraphButton type="PERSON" entityId={userId} />
            {/* Entity-scoped reports - self-hides without the reporting
                access capability. */}
            <EntityReportsPanel
              contextType="PLAYER"
              contextId={userId}
              entityName={displayName}
            />
            <PlayerPopover
              variant="toggle"
              user={user}
              onDelete={() => navigate(PERSON_BASE_URL)}
            />
          </>
        )}
        stats={(
          <>
            <HeroStat icon={GroupsOutlined} label={t('Teams')} value={teams.length} color={theme.palette.success.main} />
            <HeroStat icon={Binoculars} label={t('Findings')} value={findingsTotal ?? '-'} color={theme.palette.primary.main} />
            <HeroStat icon={TrackChangesOutlined} label={t('Injects played')} value={injectsTotal ?? '-'} color={theme.palette.warning.main} />
          </>
        )}
      />

      <Tabs
        entries={[
          {
            key: 'overview',
            label: t('Overview'),
          },
          ...(canAccessAssets
            ? [{
                key: 'graph',
                label: t('Graph'),
              }]
            : []),
        ]}
        currentTab={currentTab}
        onChange={handleChangeTab}
      />

      {canAccessAssets && currentTab === 'graph' && <EntityGraph type="PERSON" entityId={userId} variant="embedded" />}

      {currentTab === 'overview' && (
        <>
          {/* Identity + teams side by side: both sections are short, so sharing
          one grid row keeps the overview compact (they stack automatically on
          narrow viewports). */}
          <DetailSections>
            <InformationGrid title={t('Information')}>
              <Field label={t('Email address')}>{user.user_email}</Field>
              <Field label={t('First name')}>{emptyFilled(user.user_firstname)}</Field>
              <Field label={t('Last name')}>{emptyFilled(user.user_lastname)}</Field>
              <Field label={t('Organization')}>
                {user.user_organization
                  ? <Link to={`${ORGANIZATION_BASE_URL}/${user.user_organization}`}>{organizationName || user.user_organization}</Link>
                  : '-'}
              </Field>
              <Field label={t('Phone number')}>{emptyFilled(user.user_phone)}</Field>
              <Field label={t('Country')}>{emptyFilled(user.user_country)}</Field>
              <Field label={t('Tags')}>
                <ItemTags variant="list" tags={user.user_tags ?? []} />
              </Field>
            </InformationGrid>
            <Section title={t('Teams')}>
              {teams.length === 0
                ? <Empty message={t('This person is not part of any team.')} />
                : (
                    <List disablePadding>
                      {teams.map((team: Team) => (
                        <ListItem key={team.team_id} divider disablePadding>
                          <ListItemButton component={Link} to={`${TEAM_BASE_URL}/${team.team_id}`}>
                            <ListItemIcon sx={{ minWidth: 36 }}><GroupsOutlined color="primary" /></ListItemIcon>
                            <ListItemText primary={team.team_name} secondary={team.team_organization ? organizationsMap[team.team_organization]?.organization_name : undefined} />
                          </ListItemButton>
                        </ListItem>
                      ))}
                    </List>
                  )}
            </Section>
          </DetailSections>

          <SectionBlock title={t('Findings')}>
            <FindingList
              filterLocalStorageKey="person-findings"
              searchFindings={(input: SearchPaginationInput) => searchFindings(withFilter(input, 'finding_users', [userId]))}
              contextId={userId}
            />
          </SectionBlock>

          <SectionBlock title={t('Injects played')}>
            <InjectResultList
              fetchInjects={fetchInjectsPlayed}
              goTo={injectResultDetailPath}
              queryableHelpers={injectsHelpers}
              searchPaginationInput={injectsInput}
              contextId={userId}
            />
          </SectionBlock>
        </>
      )}
    </Box>
  );
};

export default PersonDetail;
