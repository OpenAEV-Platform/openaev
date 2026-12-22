import { type APIRequestContext, type APIResponse, expect } from '@playwright/test';

import { type Filter, type FilterGroup, type WidgetInput } from '../../src/utils/api-types';
import AssetGroupApiHelpers from '../api-helpers/AssetGroupApiHelpers';
import CustomDashboardApiHelpers from '../api-helpers/CustomDashboardApiHelpers';
import EndpointsApiHelpers from '../api-helpers/EndpointsApiHelpers';
import FakeAgentApiHelpers from '../api-helpers/FakeAgentApiHelpers';
import GroupApiHelpers from '../api-helpers/GroupApiHelpers';
import InjectApiHelpers from '../api-helpers/InjectApiHelpers';
import PayloadApiHelpers from '../api-helpers/PayloadApiHelpers';
import RoleApiHelpers, { type Capability } from '../api-helpers/RoleApiHelpers';
import ScenarioApiHelpers from '../api-helpers/ScenarioApiHelpers';
import SimulationApiHelpers from '../api-helpers/SimulationApiHelpers';
import UserApiHelpers from '../api-helpers/UserApiHelpers';
import { MARKINGS } from './markedAssets';
import { tenantUrl } from './url';

/**
 * The fixture of the dashboard test matrix (brainstorming/marking/task4/dashboard-test-matrix.md §1): three
 * assets played by fake agents and an asset group holding them, readers of two clearances and several rights
 * profiles, three runs producing injects, expectations, findings and vulnerable endpoints, and one dashboard
 * reading them.
 */

export const ASSET_KEYS = ['red', 'green', 'none'] as const;
export type AssetKey = typeof ASSET_KEYS[number];
const ASSET_MARKINGS: Record<AssetKey, string | null> = {
  red: MARKINGS.red,
  green: MARKINGS.green,
  none: null,
};

const FULL_READ: Capability[] = ['ACCESS_DASHBOARDS', 'ACCESS_ASSETS', 'ACCESS_FINDINGS', 'ACCESS_ASSESSMENT'];
const GRANT_ONLY: Capability[] = ['ACCESS_DASHBOARDS', 'ACCESS_ASSETS', 'ACCESS_FINDINGS'];

export const READERS = {
  'red': {
    clearance: MARKINGS.red,
    capabilities: FULL_READ,
    granted: false,
  },
  'green': {
    clearance: MARKINGS.green,
    capabilities: FULL_READ,
    granted: false,
  },
  'green-no-findings': {
    clearance: MARKINGS.green,
    capabilities: FULL_READ.filter(c => c !== 'ACCESS_FINDINGS'),
    granted: false,
  },
  'green-no-assets': {
    clearance: MARKINGS.green,
    capabilities: FULL_READ.filter(c => c !== 'ACCESS_ASSETS'),
    granted: false,
  },
  'green-granted': {
    clearance: MARKINGS.green,
    capabilities: GRANT_ONLY,
    granted: true,
  },
  'red-granted': {
    clearance: MARKINGS.red,
    capabilities: GRANT_ONLY,
    granted: true,
  },
} as const;
export type ReaderKey = keyof typeof READERS;
const READER_KEYS = Object.keys(READERS) as ReaderKey[];

/** The suffix of the seed kept for manual checks. */
export const MANUAL_SUFFIX = 'manual';

/**
 * On a domain no other account uses (reserved `.test`, never resolves): the user creation attaches an account whose
 * e-mail already exists, and the cleanup deletes it from the platform, so it must only ever find one the matrix made.
 * Short for the manual seed, so a person keeps the same login from one seed to the next; suffixed for a test run,
 * whose cleanup would otherwise delete the manual readers.
 */
export const readerLogin = (reader: ReaderKey, suffix: string) => ({
  email: suffix === MANUAL_SUFFIX ? `${reader}@e2e.test` : `${reader}-${suffix}@e2e.test`,
  password: 'p',
});

/** The assets whose agents run each inject. `group` targets the asset group holding the three assets. */
export const INJECT_TARGETS = {
  all: ['red', 'green', 'none'],
  red: ['red'],
  green: ['green'],
  none: ['none'],
  group: ['red', 'green', 'none'],
} as const satisfies Record<string, readonly AssetKey[]>;
export type InjectKey = keyof typeof INJECT_TARGETS;
const GROUP_INJECT: InjectKey = 'group';

/**
 * On the group inject, only the red agent reports a CVE: green and none are "Not vulnerable" (score 100), red fails,
 * and so does the group, whose stored verdict counts every asset. A reader without TLP:RED sees two successes under
 * a failed group (step 16).
 */
const reportsCve = (inject: InjectKey, asset: AssetKey) => inject !== GROUP_INJECT || asset === 'red';

// S1 is granted before its launch, so its simulation gets a copy of the grant; S2 after, so its simulation does not.
export const SCENARIOS = {
  S1: ['all', 'red', 'green', 'none', 'group'],
  S2: ['all', 'red', 'green', 'none'],
  S3: ['green'],
} as const satisfies Record<string, readonly InjectKey[]>;
export type ScenarioKey = keyof typeof SCENARIOS;
const SCENARIO_KEYS = Object.keys(SCENARIOS) as ScenarioKey[];

/** One CVE per run and asset: each finding belongs to one simulation, which the grant rows rely on. */
export const cveOf = (scenario: ScenarioKey, asset: AssetKey) =>
  `CVE-2026-${1000 + (SCENARIO_KEYS.indexOf(scenario) + 1) * 10 + ASSET_KEYS.indexOf(asset)}`;

const ENTITIES = {
  'asset': {
    breakdown: null,
    columns: ['asset_name'],
  },
  'scenario': {
    breakdown: 'base_assets_side',
    columns: ['name'],
  },
  'simulation': {
    breakdown: 'base_assets_side',
    columns: ['name'],
  },
  'inject': {
    breakdown: 'base_assets_side',
    columns: ['inject_title', 'inject_status'],
  },
  'expectation-inject': {
    breakdown: 'base_asset_side',
    columns: ['inject_title', 'inject_expectation_type', 'inject_expectation_status', 'inject_expectation_score'],
  },
  'finding': {
    breakdown: 'base_endpoint_side',
    columns: ['finding_value', 'finding_type'],
  },
  'vulnerable-endpoint': {
    // vulnerable_endpoint_id is not in the engine schema: the UI offers the hostname instead.
    breakdown: 'vulnerable_endpoint_hostname',
    columns: ['vulnerable_endpoint_hostname', 'vulnerable_endpoint_findings_summary'],
  },
} as const;
export type EntityKey = keyof typeof ENTITIES;
const ENTITY_KEYS = Object.keys(ENTITIES) as EntityKey[];

export type WidgetKind = 'list' | 'number' | 'breakdown';

/** What a build created so far, so even a build that failed halfway can be deleted. */
export interface CreatedIds {
  dashboards: string[];
  simulations: string[];
  scenarios: string[];
  assetGroups: string[];
  payloads: string[];
  groups: string[];
  roles: string[];
  users: string[];
  assets: string[];
}

export const noneCreated = (): CreatedIds => ({
  dashboards: [],
  simulations: [],
  scenarios: [],
  assetGroups: [],
  payloads: [],
  groups: [],
  roles: [],
  users: [],
  assets: [],
});

export interface DashboardMatrixFixture {
  suffix: string;
  created: CreatedIds;
  assets: Record<AssetKey, {
    id: string;
    name: string;
    agentId: string;
  }>;
  assetGroup: {
    id: string;
    name: string;
  };
  readers: Record<ReaderKey, {
    userId: string;
    groupId: string;
    roleId: string;
  }>;
  scenarios: Record<ScenarioKey, {
    id: string;
    simulationId: string;
    injects: Partial<Record<InjectKey, string>>;
  }>;
  dashboardId: string;
  /** `<entity>.<kind>` → widget id, plus `scenario.targeting-red` and `expectation-inject.group`. */
  widgets: Record<string, string>;
}

export const widgetKey = (entity: EntityKey, kind: WidgetKind) => `${entity}.${kind}`;
export const TARGETING_RED_WIDGET = 'scenario.targeting-red';
export const GROUP_EXPECTATIONS_WIDGET = 'expectation-inject.group';

export const dashboardUrl = (fixture: DashboardMatrixFixture) =>
  tenantUrl(`/admin/workspaces/custom_dashboards/${fixture.dashboardId}`);

const filter = (key: string, values: string[]): Filter => ({
  id: key,
  key,
  mode: 'or',
  operator: 'eq',
  values,
});

/** Admin totals once every run is indexed: S1 and S2 hit three assets, S3 one, plus the group inject of S1. */
const INDEXED_TOTALS: Partial<Record<EntityKey, number>> = {
  'inject': 10,
  'expectation-inject': 17,
  'finding': 7,
  'vulnerable-endpoint': 7,
};

export interface BuildHooks {
  /** Receives every id as soon as it is created. */
  created?: CreatedIds;
  /** Called after each creation, e.g. to save `created`: a build stopped halfway can still be deleted. */
  onCreated?: (created: CreatedIds) => void;
  /** Progress of the long steps. */
  log?: (message: string) => void;
}

/**
 * Builds the fixture as admin. Takes one to three minutes: one scheduler tick to dispatch the injects, then the
 * indexing of what the agents report.
 */
export const buildFixture = async (
  admin: APIRequestContext,
  getMarkingDefinitionId: (definition: string) => string,
  suffix: string,
  { created = noneCreated(), onCreated = () => {}, log = () => {} }: BuildHooks = {},
): Promise<DashboardMatrixFixture> => {
  const track = (kind: keyof CreatedIds, id: string) => {
    created[kind].push(id);
    onCreated(created);
  };
  const fakeAgents = new FakeAgentApiHelpers(admin);
  const endpoints = new EndpointsApiHelpers(admin);
  const groups = new GroupApiHelpers(admin);
  const roles = new RoleApiHelpers(admin);
  const users = new UserApiHelpers(admin);
  const scenarioApi = new ScenarioApiHelpers(admin);
  const simulationApi = new SimulationApiHelpers(admin);
  const injectApi = new InjectApiHelpers(admin);
  const dashboards = new CustomDashboardApiHelpers(admin);
  const assetGroupApi = new AssetGroupApiHelpers(admin);

  log('creating the assets, readers and runs');
  // Assets. Registered one after the other: concurrent registrations race on the agent source tag.
  const assets = {} as DashboardMatrixFixture['assets'];
  for (const key of ASSET_KEYS) {
    const name = `dash-${key}-${suffix}`;
    // eslint-disable-next-line no-await-in-loop
    const agent = await fakeAgents.register(name);
    track('assets', agent.assetId);
    assets[key] = {
      id: agent.assetId,
      name,
      agentId: agent.agentId,
    };
    const marking = ASSET_MARKINGS[key];
    if (marking) {
      // eslint-disable-next-line no-await-in-loop
      await endpoints.replaceMarkings([agent.assetId], [getMarkingDefinitionId(marking)]);
    }
  }

  const assetGroupName = `dash-group-${suffix}`;
  const createdGroup = await assetGroupApi.createAssetGroup(
    assetGroupName,
    ASSET_KEYS.map(key => assets[key].id),
    id => track('assetGroups', id),
  );
  const assetGroup = {
    id: createdGroup.asset_group_id,
    name: assetGroupName,
  };

  // Readers: one role and one group each, so a reader holds exactly its profile. Settled, not Promise.all: when one
  // fails, the others still creating would otherwise run on after the cleanup, which would miss what they create.
  const readers = {} as DashboardMatrixFixture['readers'];
  const readerResults = await Promise.allSettled(READER_KEYS.map(async (key) => {
    const { email, password } = readerLogin(key, suffix);
    const { clearance, capabilities } = READERS[key];
    const user = await users.createOrAttachUser(email, password, `E2E dash ${key}`);
    track('users', user.user_id);
    const role = await roles.createRole(`E2E dash ${key} ${suffix}`, [...capabilities]);
    track('roles', role.role_id);
    const group = await groups.createGroup(
      `E2E dash ${key} ${suffix}`,
      [role.role_id],
      [getMarkingDefinitionId(clearance)],
      [user.user_id],
      id => track('groups', id),
    );
    readers[key] = {
      userId: user.user_id,
      groupId: group.group_id,
      roleId: role.role_id,
    };
  }));
  const failedReader = readerResults.find(result => result.status === 'rejected');
  if (failedReader?.status === 'rejected') {
    throw new Error('Failed to build dashboard readers', { cause: failedReader.reason });
  }
  const grantedGroups = READER_KEYS.filter(key => READERS[key].granted).map(key => readers[key].groupId);
  const grantScenario = (scenarioId: string) => Promise.all(grantedGroups.map(groupId => groups.addGrantToGroup(groupId, {
    grant_name: 'OBSERVER',
    grant_resource: scenarioId,
    grant_resource_type: 'SCENARIO',
  })));

  // Runs.
  // Unique name: its contract is found by name, and a payload left by an interrupted build must not match too.
  const payload = await new PayloadApiHelpers(admin).createCvePayload(`E2E dash CVE ${suffix} ${Date.now()}`);
  track('payloads', payload.payloadId);
  const scenarios = {} as DashboardMatrixFixture['scenarios'];
  for (const key of SCENARIO_KEYS) {
    // eslint-disable-next-line no-await-in-loop
    const scenario = await scenarioApi.createScenario(`Dash ${key} ${suffix}`);
    track('scenarios', scenario.scenario_id);
    // eslint-disable-next-line no-await-in-loop
    await Promise.all(SCENARIOS[key].map(inject => scenarioApi.createInject(scenario.scenario_id, {
      inject_title: `Dash ${key} ${inject} ${suffix}`,
      inject_injector_contract: payload.contractId,
      ...(inject === GROUP_INJECT
        ? { inject_asset_groups: [assetGroup.id] }
        : { inject_assets: INJECT_TARGETS[inject].map(asset => assets[asset].id) }),
      inject_depends_duration: 0,
      inject_content: {},
    })));
    scenarios[key] = {
      id: scenario.scenario_id,
      simulationId: '',
      injects: {},
    };
  }
  await grantScenario(scenarios.S1.id);
  for (const key of SCENARIO_KEYS) {
    // eslint-disable-next-line no-await-in-loop
    scenarios[key].simulationId = (await scenarioApi.launch(scenarios[key].id)).simulation_id;
    track('simulations', scenarios[key].simulationId);
    // eslint-disable-next-line no-await-in-loop
    const injects = await simulationApi.getInjects(scenarios[key].simulationId);
    for (const inject of SCENARIOS[key]) {
      const found = injects.find(i => i.inject_title === `Dash ${key} ${inject} ${suffix}`);
      if (!found) {
        throw new Error(`Inject ${inject} missing from the simulation of ${key}`);
      }
      scenarios[key].injects[inject] = found.inject_id;
    }
  }
  await grantScenario(scenarios.S2.id);

  // Agents report: InjectsExecutionJob dispatches once a minute, and an agent's trace is refused until PENDING.
  const runInjects = SCENARIO_KEYS.flatMap(scenario => SCENARIOS[scenario].map(inject => ({
    scenario,
    inject,
    injectId: scenarios[scenario].injects[inject] as string,
  })));
  log('waiting for the scheduler to dispatch the injects (up to a minute)');
  await expect.poll(
    () => Promise.all(runInjects.map(async ({ injectId }) => (await injectApi.getStatus(injectId)).status_name)),
    {
      message: 'every inject should be dispatched to the fake agents',
      intervals: [2_000],
      timeout: 90_000,
    },
  ).toEqual(runInjects.map(() => 'PENDING'));
  log('the fake agents report their CVEs');
  // One trace at a time: two injects of a run report the same CVE on the same asset, and concurrent writes of the
  // same finding make the callback fail (500).
  for (const { scenario, inject, injectId } of runInjects) {
    for (const asset of INJECT_TARGETS[inject]) {
      const { agentId, name } = assets[asset];
      // eslint-disable-next-line no-await-in-loop
      await fakeAgents.execute(agentId, injectId, reportsCve(inject, asset) ? `${cveOf(scenario, asset)} ${name} high` : 'no vulnerability found');
      // eslint-disable-next-line no-await-in-loop
      await fakeAgents.complete(agentId, injectId, 'EXECUTED');
    }
  }

  // Dashboard: per entity a list, a number and, when it references assets, a breakdown by asset.
  const simulationIds = SCENARIO_KEYS.map(key => scenarios[key].simulationId);
  const scopeOf: Record<EntityKey, Filter> = {
    'asset': filter('base_id', ASSET_KEYS.map(key => assets[key].id)),
    'scenario': filter('base_id', SCENARIO_KEYS.map(key => scenarios[key].id)),
    'simulation': filter('base_id', simulationIds),
    'inject': filter('base_simulation_side', simulationIds),
    'expectation-inject': filter('base_simulation_side', simulationIds),
    'finding': filter('base_simulation_side', simulationIds),
    'vulnerable-endpoint': filter('base_simulation_side', simulationIds),
  };
  const dashboard = await dashboards.createDashboard(`Dash matrix ${suffix}`);
  track('dashboards', dashboard.custom_dashboard_id);
  const widgets: Record<string, string> = {};
  let row = 0;
  const add = async (key: string, input: Omit<WidgetInput, 'widget_layout'>) => {
    const widget = await dashboards.addWidget(dashboard.custom_dashboard_id, {
      ...input,
      widget_layout: {
        widget_layout_x: (row % 3) * 4,
        widget_layout_y: Math.floor(row / 3) * 4,
        widget_layout_w: 4,
        widget_layout_h: 4,
      },
    });
    row += 1;
    widgets[key] = widget.widget_id;
  };
  const common = {
    time_range: 'ALL_TIME',
    date_attribute: 'base_created_at',
  } as const;
  for (const entity of ENTITY_KEYS) {
    const scope: FilterGroup = {
      mode: 'and',
      filters: [filter('base_entity', [entity]), scopeOf[entity]],
    };
    const { breakdown, columns } = ENTITIES[entity];
    // eslint-disable-next-line no-await-in-loop -- widgets are laid out in order
    await add(widgetKey(entity, 'list'), {
      widget_type: 'list',
      widget_config: {
        ...common,
        widget_configuration_type: 'list',
        title: `${entity} list`,
        // Name and sort set as the UI sets them: the edit form refuses a list widget without them.
        perspective: {
          name: '',
          filter: scope,
        },
        sorts: [{
          fieldName: 'base_created_at',
          direction: 'DESC',
        }],
        columns: [...columns],
        limit: 100,
      },
    });
    // eslint-disable-next-line no-await-in-loop
    await add(widgetKey(entity, 'number'), {
      widget_type: 'number',
      widget_config: {
        ...common,
        widget_configuration_type: 'flat',
        title: `${entity} number`,
        series: [{
          name: '',
          filter: scope,
        }],
      },
    });
    if (breakdown) {
      // eslint-disable-next-line no-await-in-loop
      await add(widgetKey(entity, 'breakdown'), {
        widget_type: 'vertical-barchart',
        widget_config: {
          ...common,
          widget_configuration_type: 'structural-histogram',
          title: `${entity} by asset`,
          mode: 'structural',
          field: breakdown,
          limit: 100,
          // Named like the UI names it: the bar chart draws nothing for a series without a name.
          series: [{
            name: '',
            filter: scope,
          }],
        },
      });
    }
  }
  await add(TARGETING_RED_WIDGET, {
    widget_type: 'number',
    widget_config: {
      ...common,
      widget_configuration_type: 'flat',
      title: 'scenarios targeting the red asset',
      series: [{
        name: '',
        filter: {
          mode: 'and',
          filters: [filter('base_entity', ['scenario']), scopeOf.scenario, filter('base_assets_side', [assets.red.id])],
        },
      }],
    },
  });

  await add(GROUP_EXPECTATIONS_WIDGET, {
    widget_type: 'list',
    widget_config: {
      ...common,
      widget_configuration_type: 'list',
      title: 'asset group expectations',
      perspective: {
        name: '',
        filter: {
          mode: 'and',
          filters: [filter('base_entity', ['expectation-inject']), scopeOf['expectation-inject'], filter('base_asset_group_side', [assetGroup.id])],
        },
      },
      sorts: [{
        fieldName: 'base_created_at',
        direction: 'DESC',
      }],
      // The list prints these two as raw ids: the group row has a group and no asset.
      columns: ['inject_title', 'base_asset_side', 'base_asset_group_side', 'inject_expectation_status', 'inject_expectation_score'],
      limit: 100,
    },
  });

  // The Statistics tab of SIM1 shows the matrix dashboard (M17).
  await simulationApi.setCustomDashboard(scenarios.S1.simulationId, dashboard.custom_dashboard_id);

  log('waiting for the runs to be indexed (up to two minutes)');
  // Indexing is asynchronous: wait until the admin counts every document the runs produced.
  await expect.poll(
    () => Promise.all(Object.keys(INDEXED_TOTALS).map(entity => dashboards.count(widgets[widgetKey(entity as EntityKey, 'number')]))),
    {
      message: 'the runs should be indexed',
      intervals: [5_000],
      timeout: 120_000,
    },
  ).toEqual(Object.values(INDEXED_TOTALS));

  return {
    suffix,
    created,
    assets,
    assetGroup,
    readers,
    scenarios,
    dashboardId: dashboard.custom_dashboard_id,
    widgets,
  };
};

/**
 * Deletes what a build created, users included. One object at a time, in dependency order: in parallel, a
 * simulation was once left behind, and its injects kept the payload in use.
 *
 * @returns the ids it could not delete and why: a deletion answered neither OK nor 404 (already gone) keeps its
 * id, for the caller to save for the next clean rather than lose it
 */
export const deleteFixture = async (admin: APIRequestContext, created: CreatedIds): Promise<{
  left: CreatedIds;
  failures: string[];
}> => {
  const dashboards = new CustomDashboardApiHelpers(admin);
  const simulations = new SimulationApiHelpers(admin);
  const scenarios = new ScenarioApiHelpers(admin);
  const payloads = new PayloadApiHelpers(admin);
  const groups = new GroupApiHelpers(admin);
  const roles = new RoleApiHelpers(admin);
  const users = new UserApiHelpers(admin);
  const endpoints = new EndpointsApiHelpers(admin);
  const assetGroups = new AssetGroupApiHelpers(admin);
  const steps: [keyof CreatedIds, (id: string) => Promise<APIResponse>][] = [
    ['dashboards', id => dashboards.deleteDashboard(id)],
    ['simulations', id => simulations.deleteSimulation(id)],
    ['scenarios', id => scenarios.deleteScenario(id)],
    ['assetGroups', id => assetGroups.deleteAssetGroup(id)],
    ['payloads', id => payloads.deletePayload(id)],
    ['groups', id => groups.deleteGroup(id)],
    ['roles', id => roles.deleteRole(id)],
    ['users', id => users.deletePlatformUser(id)],
    ['assets', id => endpoints.deleteEndpoint(id)],
  ];
  const left = noneCreated();
  const failures: string[] = [];
  for (const [kind, remove] of steps) {
    for (const id of created[kind]) {
      // eslint-disable-next-line no-await-in-loop
      const response = await remove(id);
      if (!response.ok() && response.status() !== 404) {
        left[kind].push(id);
        // eslint-disable-next-line no-await-in-loop
        failures.push(`${kind} ${id}: ${response.status()} ${(await response.text()).slice(0, 200)}`);
      }
    }
  }
  return {
    left,
    failures,
  };
};

/** What a person needs to check the matrix by hand. */
export const fixtureSummary = (fixture: DashboardMatrixFixture, appUrl: string) => [
  `Dashboard: ${appUrl}${dashboardUrl(fixture)}`,
  'Readers (email / password):',
  ...READER_KEYS.map((key) => {
    const { email, password } = readerLogin(key, fixture.suffix);
    return `  ${key.padEnd(18)} ${email} / ${password}`;
  }),
  'Assets:',
  ...ASSET_KEYS.map(key => `  ${key.padEnd(6)} ${fixture.assets[key].name} (${fixture.assets[key].id})`),
  `  group  ${fixture.assetGroup.name} (${fixture.assetGroup.id}): the three assets`,
  'Runs (scenario / simulation, CVE per asset):',
  ...SCENARIO_KEYS.map(key => `  ${key} ${fixture.scenarios[key].id} / ${fixture.scenarios[key].simulationId} `
    + `(${ASSET_KEYS.filter(asset => SCENARIOS[key].some(inject => (INJECT_TARGETS[inject] as readonly AssetKey[]).includes(asset)))
      .map(asset => `${asset}: ${cveOf(key, asset)}`).join(', ')})`),
].join('\n');
