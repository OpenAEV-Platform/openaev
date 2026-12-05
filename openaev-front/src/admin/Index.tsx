import { Box } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { lazy, Suspense, useEffect } from 'react';
import { Navigate, Route, Routes, useNavigate, useParams } from 'react-router';
import { type CSSObject } from 'tss-react';
import { makeStyles } from 'tss-react/mui';
import { useLocalStorage } from 'usehooks-ts';

import { fetchAttackPatterns } from '../actions/AttackPattern';
import { fetchDomains } from '../actions/domains/domain-actions';
import { type LoggedHelper } from '../actions/helper';
import { fetchKillChainPhases } from '../actions/KillChainPhase';
import { fetchMarkingDefinitions } from '../actions/marking_definitions/marking-definition-actions';
import { fetchTags } from '../actions/tags/tag-action';
import { errorWrapper } from '../components/Error';
import Loader from '../components/Loader';
import NotFound from '../components/NotFound';
import useBannerSettings from '../public/components/systembanners/useBannerSettings';
import { useHelper } from '../store';
import { useAppDispatch } from '../utils/hooks';
import useAuth from '../utils/hooks/useAuth';
import useDataLoader from '../utils/hooks/useDataLoader';
import ProtectedRoute from '../utils/permissions/ProtectedRoute';
import { ACTIONS, SUBJECTS } from '../utils/permissions/types';
import { isFeatureEnabled } from '../utils/utils';
import ChatbotProvider from './components/ariane/ChatbotProvider';
import { useChatbotContentMargin, useChatbotContentTransition } from './components/ariane/useChatbotHooks';
import { GETTING_STARTED_LOCAL_STORAGE_KEY } from './components/getting_started/GettingStartedPage';
import GettingStartedRoutes, { GETTING_STARTED_URI } from './components/getting_started/GettingStartedRoutes';
import { ASSESSMENT_ACCESS_CHECKS } from './components/nav/config/assessment.config';
import { SETTINGS_ACCESS_CHECKS } from './components/nav/config/settings.config';
import LeftBar from './components/nav/LeftBar';
import NewsFeedToastManager from './components/nav/NewsFeedToastManager';
import TopBar from './components/nav/TopBar';
import DeployScenario from './components/scenarios/DeployScenario';

const Home = lazy(() => import('./components/Home'));
const DashboardResults = lazy(() => import('./components/workspaces/custom_dashboards/results/DashboardResults'));
const InjectIndex = lazy(() => import('./components/simulations/simulation/injects/InjectIndex'));
const IndexProfile = lazy(() => import('./components/profile/Index'));
const ProfileNotifications = lazy(() => import('./components/profile/notifications/Notifications'));
const ProfileTriggers = lazy(() => import('./components/profile/triggers/Triggers'));
const ProfileNewsFeed = lazy(() => import('./components/profile/news_feed/NewsFeed'));
const FullTextSearch = lazy(() => import('./components/search/FullTextSearch'));
const Findings = lazy(() => import('./components/findings/Findings'));
const FindingOverview = lazy(() => import('./components/findings/FindingOverview'));
const Graph = lazy(() => import('./components/graph/Graph'));
const Exercises = lazy(() => import('./components/simulations/Simulations'));
const IndexExercise = lazy(() => import('./components/simulations/simulation/Index'));
const SimulationInjectCreation = lazy(() => import('./components/simulations/simulation/injects/SimulationInjectCreationRoute'));
const AtomicTestings = lazy(() => import('./components/atomic_testings/AtomicTestings'));
const AtomicTestingCreation = lazy(() => import('./components/atomic_testings/AtomicTestingCreation'));
const IndexAtomicTesting = lazy(() => import('./components/atomic_testings/atomic_testing/Index'));
const Scenarios = lazy(() => import('./components/scenarios/Scenarios'));
const IndexScenario = lazy(() => import('./components/scenarios/scenario/Index'));
const ScenariosAvailable = lazy(() => import('./components/scenarios/catalog/ScenariosAvailable'));
const AutonomousRun = lazy(() => import('./components/autonomous/AutonomousRun'));
const Endpoints = lazy(() => import('./components/assets/endpoints/Endpoints'));
const AssetDetail = lazy(() => import('./components/assets/asset/AssetDetail'));
const AssetGroups = lazy(() => import('./components/assets/asset_groups/AssetGroups'));
const LabVms = lazy(() => import('./components/assets/vms/LabVms'));
const AssetGroupDetail = lazy(() => import('./components/assets/asset_groups/AssetGroupDetail'));
const SecurityPlatforms = lazy(() => import('./components/assets/security_platforms/SecurityPlatforms'));
const SecurityPlatformDetail = lazy(() => import('./components/assets/security_platforms/SecurityPlatformDetail'));
const Persons = lazy(() => import('./components/teams/Players'));
const PersonDetail = lazy(() => import('./components/teams/persons/PersonDetail'));
const TeamsList = lazy(() => import('./components/teams/Teams'));
const TeamDetail = lazy(() => import('./components/teams/teams/TeamDetail'));
const OrganizationsList = lazy(() => import('./components/teams/OrganizationsList'));
const OrganizationDetail = lazy(() => import('./components/teams/organizations/OrganizationDetail'));
const IndexComponents = lazy(() => import('./components/components/Index'));
const IndexIntegrations = lazy(() => import('./components/integrations/Index'));
const IndexAgents = lazy(() => import('./components/agents/Agents'));
const IndexCustomDashboard = lazy(() => import('./components/workspaces/custom_dashboards/Index'));
const IndexReporting = lazy(() => import('./components/reporting/Index'));
const IndexSettings = lazy(() => import('./components/settings/Index'));
const ThreatArsenal = lazy(() => import('./components/threat_arsenal/ThreatArsenal'));
const ThreatArsenalAvailable = lazy(() => import('./components/threat_arsenal/catalog/ThreatArsenalAvailable'));
const Credentials = lazy(() => import('./components/assets/credentials/Credentials'));
const CredentialDetail = lazy(() => import('./components/assets/credentials/CredentialDetailPage'));

// Param-preserving redirects for the legacy nested asset URLs
// (/admin/assets/details/:id, /admin/assets/endpoints/:id,
//  /admin/assets/asset_groups/:id, /admin/assets/security_platforms/:id).
const LegacyAssetDetailRedirect = () => {
  const { assetId, endpointId } = useParams() as {
    assetId?: string;
    endpointId?: string;
  };
  return <Navigate to={`/admin/assets/${assetId ?? endpointId}`} replace={true} />;
};
const LegacyAssetGroupDetailRedirect = () => {
  const { assetGroupId } = useParams() as { assetGroupId: string };
  return <Navigate to={`/admin/asset_groups/${assetGroupId}`} replace={true} />;
};
const LegacySecurityPlatformDetailRedirect = () => {
  const { securityPlatformId } = useParams() as { securityPlatformId: string };
  return <Navigate to={`/admin/security_platforms/${securityPlatformId}`} replace={true} />;
};

const useStyles = makeStyles()(theme => ({ toolbar: theme.mixins.toolbar as CSSObject }));

const Index = () => {
  const theme = useTheme();

  const { classes } = useStyles();
  const navigate = useNavigate();
  const dispatch = useAppDispatch();
  const { logged, settings } = useHelper((helper: LoggedHelper) => {
    return {
      logged: helper.logged(),
      settings: helper.getPlatformSettings(),
    };
  });

  useEffect(() => {
    if (logged.isOnlyPlayer) {
      navigate('/');
    }
  }, [logged]);

  const chatbotMargin = useChatbotContentMargin();
  const chatbotTransition = useChatbotContentTransition(theme);
  const isCredentialAssetEnabled = isFeatureEnabled('CREDENTIAL_ASSET');
  const isCatalogEnabled = isFeatureEnabled('CATALOG');
  const isExplorationGraphEnabled = isFeatureEnabled('EXPLORATION_GRAPH');
  const isMarkingEnabled = isFeatureEnabled('MARKING');
  const isLabEnabled = isFeatureEnabled('LAB');

  const { currentUserTenant } = useAuth();

  const boxSx = {
    flexGrow: 1,
    paddingTop: 2,
    paddingLeft: 2.5,
    paddingRight: 2.5,
    // Bottom breathing room for every page, set once.
    paddingBottom: 3,
    marginRight: chatbotMargin > 0 ? `${chatbotMargin}px` : 0,
    transition: chatbotTransition,
    // `clip`, not `hidden`: `hidden` makes this a scroll container, and a sticky
    // descendant then resolves against a box that never scrolls.
    overflowX: 'clip' as const,
    // A flex item is sized by its own content unless told otherwise. `hidden`
    // used to grant that exemption implicitly; `clip` does not, so a wide table
    // would push the shell past the viewport and give the page a horizontal
    // scrollbar. Said explicitly, it holds whichever overflow value is used.
    minWidth: 0,
  };
  // load taxonomies at login and reload tenant-scoped data on tenant switch
  useDataLoader(() => {
    dispatch(fetchAttackPatterns());
    dispatch(fetchKillChainPhases());
    dispatch(fetchTags());
    dispatch(fetchDomains());
    if (isMarkingEnabled) {
      dispatch(fetchMarkingDefinitions());
    }
  }, [currentUserTenant?.tenant_id, isMarkingEnabled]);
  const { bannerHeight, bannerHeightNumber } = useBannerSettings(settings);
  const [goToGettingStarted, setGoToGettingStarted] = useLocalStorage<boolean>(GETTING_STARTED_LOCAL_STORAGE_KEY, true);
  useEffect(() => {
    if (goToGettingStarted) {
      navigate('/admin/' + GETTING_STARTED_URI, { replace: true });
      setGoToGettingStarted(false);
    }
  }, [goToGettingStarted, navigate, setGoToGettingStarted]);

  return (
    <Box
      sx={{
        display: 'flex',
        minWidth: 1400,
        // Lock the shell to the viewport (minus any system banners) so <main> matches the
        // viewport height instead of the sidebar's content height. Without this the app is only
        // as tall as the left menu, which leaves full-height pages (e.g. the dashboard results
        // page) either short with a gap or overflowing into a body scrollbar depending on the
        // viewport. minHeight (not height) still lets genuinely long pages grow and body-scroll.
        minHeight: `calc(100dvh - ${2 * bannerHeightNumber}px)`,
        marginTop: bannerHeight,
        marginBottom: bannerHeight,
      }}
    >
      <TopBar />
      <NewsFeedToastManager />
      <LeftBar />
      <Box component="main" sx={boxSx}>
        <div className={classes.toolbar} />
        <Suspense fallback={<Loader />}>
          <Routes>
            {/* Static segments rank above the profile wildcard in React Router */}
            <Route path="profile/notifications" element={errorWrapper(ProfileNotifications)()} />
            <Route path="profile/triggers" element={errorWrapper(ProfileTriggers)()} />
            <Route path="profile/news-feed" element={errorWrapper(ProfileNewsFeed)({ tab: 'blog_posts' })} />
            <Route path="profile/news-feed/github-releases" element={errorWrapper(ProfileNewsFeed)({ tab: 'github_releases' })} />
            <Route path="profile/news-feed/settings" element={errorWrapper(ProfileNewsFeed)({ tab: 'settings' })} />
            <Route path="profile/*" element={errorWrapper(IndexProfile)()} />
            {/* Home guards itself: the capability depends on which home dashboard it resolves */}
            <Route path="" element={errorWrapper(Home)()} />
            <Route path="results" element={errorWrapper(DashboardResults)()} />
            <Route path="fulltextsearch" element={errorWrapper(FullTextSearch)()} />
            {/* The Graph page exists only with the exploration graph preview feature on. */}
            {isExplorationGraphEnabled && (
              <Route
                path="graph"
                element={(
                  <ProtectedRoute
                    checks={[{
                      action: ACTIONS.ACCESS,
                      subject: SUBJECTS.ASSETS,
                    }]}
                    Component={errorWrapper(Graph)()}
                  />
                )}
              />
            )}
            <Route
              path="findings"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.FINDINGS,
                  }]}
                  Component={errorWrapper(Findings)()}
                />
              )}
            />
            <Route
              path="findings/:findingId"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.FINDINGS,
                  }]}
                  Component={errorWrapper(FindingOverview)()}
                />
              )}
            />
            <Route
              path="simulations"
              element={(
                <ProtectedRoute
                  checks={ASSESSMENT_ACCESS_CHECKS}
                  Component={errorWrapper(Exercises)()}
                />
              )}
            />
            {/* Inject creation is a full-page flow and MUST be declared before the
                inject-detail route below: `injects/:injectId/*` would otherwise
                capture `injects/create` (injectId="create") and mount the detail
                view, which loads forever. The static `create` segment ranks these
                two routes above both `injects/:injectId/*` and `:exerciseId/*`. */}
            <Route
              path="simulations/:exerciseId/injects/create"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.MANAGE,
                    subject: SUBJECTS.ASSESSMENT,
                  }, {
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.RESOURCE,
                    resourceURIParamName: 'exerciseId',
                  }]}
                  Component={errorWrapper(SimulationInjectCreation)()}
                />
              )}
            />
            <Route
              path="simulations/:exerciseId/injects/create/:contractId"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.MANAGE,
                    subject: SUBJECTS.ASSESSMENT,
                  }, {
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.RESOURCE,
                    resourceURIParamName: 'exerciseId',
                  }]}
                  Component={errorWrapper(SimulationInjectCreation)()}
                />
              )}
            />
            <Route
              path="simulations/:exerciseId/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSESSMENT,
                  }, {
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.RESOURCE,
                    resourceURIParamName: 'exerciseId',
                  }]}
                  Component={errorWrapper(IndexExercise)()}
                />
              )}
            />
            <Route
              path="simulations/:exerciseId/injects/:injectId/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSESSMENT,
                  }, {
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.RESOURCE,
                    resourceURIParamName: 'exerciseId',
                  }]}
                  Component={errorWrapper(InjectIndex)()}
                />
              )}
            />
            <Route
              path="atomic_testings"
              element={(
                <ProtectedRoute
                  checks={ASSESSMENT_ACCESS_CHECKS}
                  Component={errorWrapper(AtomicTestings)()}
                />
              )}
            />
            {/* Creation requires the same Manage Assessment capability as the create button. */}
            <Route
              path="atomic_testings/create"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.MANAGE,
                    subject: SUBJECTS.ASSESSMENT,
                  }]}
                  Component={errorWrapper(AtomicTestingCreation)()}
                />
              )}
            />
            <Route
              path="atomic_testings/create/:contractId"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.MANAGE,
                    subject: SUBJECTS.ASSESSMENT,
                  }]}
                  Component={errorWrapper(AtomicTestingCreation)()}
                />
              )}
            />
            <Route
              path="atomic_testings/:injectId/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSESSMENT,
                  }, {
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.RESOURCE,
                    resourceURIParamName: 'injectId',
                  }]}
                  Component={errorWrapper(IndexAtomicTesting)()}
                />
              )}
            />
            <Route
              path="scenarios"
              element={(
                <ProtectedRoute
                  checks={ASSESSMENT_ACCESS_CHECKS}
                  Component={errorWrapper(Scenarios)()}
                />
              )}
            />
            {isCatalogEnabled && (
              <Route
                path="scenarios/available"
                element={(
                  <ProtectedRoute
                    checks={ASSESSMENT_ACCESS_CHECKS}
                    Component={errorWrapper(ScenariosAvailable)()}
                  />
                )}
              />
            )}
            <Route
              path="autonomous/:runId"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSESSMENT,
                  }]}
                  Component={errorWrapper(AutonomousRun)()}
                />
              )}
            />
            <Route path="deploy-scenario/:serviceInstanceId/:fileId" element={errorWrapper(DeployScenario)()} />
            <Route
              path="scenarios/:scenarioId/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSESSMENT,
                  }, {
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.RESOURCE,
                    resourceURIParamName: 'scenarioId',
                  }]}
                  Component={errorWrapper(IndexScenario)()}
                />
              )}
            />
            {/* Assets / Asset groups / Security platforms are flat top-level
                sections (list at /admin/<section>, detail at /admin/<section>/:id,
                like persons or teams). The static legacy aliases below rank above
                the dynamic ":assetId" route in React Router. */}
            <Route
              path="assets"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSETS,
                  }]}
                  Component={errorWrapper(Endpoints)()}
                />
              )}
            />
            {/* Hackathon mockup (disposable lab): Active at /admin/vms, Available at /admin/vms/available. */}
            {isLabEnabled && (
              <Route
                path="vms/*"
                element={(
                  <ProtectedRoute
                    checks={[{
                      action: ACTIONS.ACCESS,
                      subject: SUBJECTS.ASSETS,
                    }]}
                    Component={errorWrapper(LabVms)()}
                  />
                )}
              />
            )}
            <Route path="assets/inventory" element={<Navigate to="/admin/assets" replace={true} />} />
            <Route path="assets/endpoints" element={<Navigate to="/admin/assets" replace={true} />} />
            <Route path="assets/ai_targets" element={<Navigate to="/admin/assets" replace={true} />} />
            <Route path="assets/details/:assetId/*" element={<LegacyAssetDetailRedirect />} />
            <Route path="assets/endpoints/:endpointId/*" element={<LegacyAssetDetailRedirect />} />
            <Route path="assets/asset_groups" element={<Navigate to="/admin/asset_groups" replace={true} />} />
            <Route path="assets/asset_groups/:assetGroupId/*" element={<LegacyAssetGroupDetailRedirect />} />
            <Route path="assets/security_platforms" element={<Navigate to="/admin/security_platforms" replace={true} />} />
            <Route path="assets/security_platforms/:securityPlatformId/*" element={<LegacySecurityPlatformDetailRedirect />} />
            <Route
              path="assets/:assetId/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSETS,
                  }]}
                  Component={errorWrapper(AssetDetail)()}
                />
              )}
            />
            { isCredentialAssetEnabled && (
              <>
                <Route
                  path="credentials"
                  element={(
                    <ProtectedRoute
                      checks={[{
                        action: ACTIONS.ACCESS,
                        subject: SUBJECTS.CREDENTIALS,
                      }]}
                      Component={errorWrapper(Credentials)()}
                    />
                  )}
                />
                <Route
                  path="credentials/:credentialId/*"
                  element={(
                    <ProtectedRoute
                      checks={[{
                        action: ACTIONS.ACCESS,
                        subject: SUBJECTS.CREDENTIALS,
                      }]}
                      Component={errorWrapper(CredentialDetail)()}
                    />
                  )}
                />
              </>
            )}
            <Route
              path="security_platforms"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.SECURITY_PLATFORMS,
                  }]}
                  Component={errorWrapper(SecurityPlatforms)()}
                />
              )}
            />
            <Route
              path="security_platforms/:securityPlatformId/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.SECURITY_PLATFORMS,
                  }]}
                  Component={errorWrapper(SecurityPlatformDetail)()}
                />
              )}
            />
            <Route
              path="asset_groups"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSETS,
                  }]}
                  Component={errorWrapper(AssetGroups)()}
                />
              )}
            />
            <Route
              path="asset_groups/:assetGroupId/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.ASSETS,
                  }]}
                  Component={errorWrapper(AssetGroupDetail)()}
                />
              )}
            />
            {/* Persons / Teams / Organizations are top-level sections (no shared
                "teams" parent segment). Static back-compat aliases below rank
                above the dynamic ":teamId" route in React Router. */}
            <Route path="persons" element={errorWrapper(Persons)()} />
            <Route path="persons/:userId/*" element={errorWrapper(PersonDetail)()} />
            <Route path="teams" element={errorWrapper(TeamsList)()} />
            <Route path="teams/persons" element={<Navigate to="/admin/persons" replace={true} />} />
            <Route path="teams/players" element={<Navigate to="/admin/persons" replace={true} />} />
            <Route path="teams/teams" element={<Navigate to="/admin/teams" replace={true} />} />
            <Route path="teams/organizations" element={<Navigate to="/admin/organizations" replace={true} />} />
            <Route path="teams/:teamId/*" element={errorWrapper(TeamDetail)()} />
            <Route
              path="organizations"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.TENANT_SETTINGS,
                  }]}
                  Component={errorWrapper(OrganizationsList)()}
                />
              )}
            />
            <Route
              path="organizations/:organizationId/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.TENANT_SETTINGS,
                  }]}
                  Component={errorWrapper(OrganizationDetail)()}
                />
              )}
            />
            <Route path="components/*" element={errorWrapper(IndexComponents)()} />
            <Route
              path="workspaces/custom_dashboards/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.DASHBOARDS,
                  }]}
                  Component={errorWrapper(IndexCustomDashboard)()}
                />
              )}
            />
            <Route
              path="reporting/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.REPORTINGS,
                  }]}
                  Component={errorWrapper(IndexReporting)()}
                />
              )}
            />
            <Route
              path="threat-arsenal"
              element={errorWrapper(ThreatArsenal)()}
            />
            {isCatalogEnabled && (
              <Route
                path="threat-arsenal/available"
                element={errorWrapper(ThreatArsenalAvailable)()}
              />
            )}
            <Route
              path="integrations/*"
              element={(
                <ProtectedRoute
                  checks={[{
                    action: ACTIONS.ACCESS,
                    subject: SUBJECTS.TENANT_SETTINGS,
                  }]}
                  Component={errorWrapper(IndexIntegrations)()}
                />
              )}
            />
            <Route path="agents/*" element={errorWrapper(IndexAgents)()} />
            {GettingStartedRoutes}
            <Route
              path="settings/*"
              element={(
                <ProtectedRoute
                  checks={SETTINGS_ACCESS_CHECKS}
                  Component={errorWrapper(IndexSettings)()}
                />
              )}
            />
            {/* Not found */}
            <Route path="*" element={<NotFound />} />
          </Routes>
        </Suspense>
      </Box>
    </Box>
  );
};

const IndexWithChatbot = () => (
  <ChatbotProvider>
    <Index />
  </ChatbotProvider>
);

export default IndexWithChatbot;
