import { type APIRequestContext, expect } from '@playwright/test';

import { type EsBase } from '../../../src/utils/api-types';
import CustomDashboardApiHelpers from '../../api-helpers/CustomDashboardApiHelpers';
import EndpointsApiHelpers from '../../api-helpers/EndpointsApiHelpers';
import GroupApiHelpers from '../../api-helpers/GroupApiHelpers';
import { test } from '../../fixtures';
import { newRequestContextAs, newRequestContextForUser } from '../../utils/auth';
import {
  type AssetKey,
  buildFixture,
  cveOf,
  type DashboardMatrixFixture,
  deleteFixture,
  type EntityKey,
  GROUP_EXPECTATIONS_WIDGET,
  INJECT_TARGETS,
  noneCreated,
  readerLogin,
  type ScenarioKey,
  SCENARIOS,
  TARGETING_RED_WIDGET,
  widgetKey,
} from '../../utils/dashboardMatrix';
import { MARKINGS } from '../../utils/markedAssets';

// Sections 2.1 (marking), 2.2 (RBAC) and 2.3 (grants) of brainstorming/marking/task4/dashboard-test-matrix.md: one
// test per row and column. The widgets are read through the endpoints the dashboard page calls, as each reader.

const READERS = ['red', 'green'] as const;
type Reader = typeof READERS[number];

/** `green` minus one capability (section 2.2). */
const RBAC_READERS = ['green-no-findings', 'green-no-assets'] as const;
type RbacReader = typeof RBAC_READERS[number];

/** No ACCESS_ASSESSMENT: S1 and S2 granted, SIM1 through the copy of the S1 grant at its launch (section 2.3). */
const GRANT_READERS = ['green-granted', 'red-granted'] as const;
type GrantReader = typeof GRANT_READERS[number];
const CLEARANCE_OF: Record<GrantReader, Reader> = {
  'green-granted': 'green',
  'red-granted': 'red',
};

type Viewer = Reader | RbacReader | GrantReader;

/** The expectations of SIM1 a granted reader gets: 10, less the 3 rows of the red asset for green. */
const GRANTED_EXPECTATIONS: Record<GrantReader, number> = {
  'green-granted': 7,
  'red-granted': 10,
};

/**
 * The assets each RBAC reader gets as asset documents (`ACCESS_ASSETS`), and those whose findings it gets
 * (`ACCESS_FINDINGS`). Scenarios, simulations, injects and expectations need neither: as for `green`.
 */
const RBAC: Record<RbacReader, {
  assets: AssetKey[];
  findingsOf: AssetKey[];
}> = {
  'green-no-findings': {
    assets: ['green', 'none'],
    findingsOf: [],
  },
  'green-no-assets': {
    assets: [],
    findingsOf: ['green', 'none'],
  },
};

const VISIBLE: Record<Reader, AssetKey[]> = {
  red: ['red', 'green', 'none'],
  green: ['green', 'none'],
};

/** The totals of the number widgets that differ between the readers. */
const TOTALS: Record<Reader, {
  expectations: number;
  findings: number;
  vulnerableEndpoints: number;
  targetingRed: number;
}> = {
  red: {
    expectations: 17,
    findings: 7,
    vulnerableEndpoints: 7,
    targetingRed: 2,
  },
  green: {
    expectations: 12,
    findings: 5,
    vulnerableEndpoints: 5,
    targetingRed: 0,
  },
};

/** The result of each asset on the group inject: only the red agent reports a CVE. */
const GROUP_INJECT_RESULT: Record<AssetKey, string> = {
  red: 'FAILED',
  green: 'SUCCESS',
  none: 'SUCCESS',
};

/** The status of the S1 red inject, as the inject page shows it (ADR-024): green sees none of its targets. */
const RED_INJECT_STATUS: Record<Reader, string> = {
  red: 'EXECUTED',
  green: 'NOT_VISIBLE',
};

/**
 * The group row of the group inject, as [status, score], recomputed from the assets the reader sees as on the inject
 * page (option 4 of step 16): green sees two successes.
 */
const GROUP_ROWS: Record<Reader, [string, number][]> = {
  red: [['FAILED', 0]],
  green: [['SUCCESS', 100]],
};

const SCENARIO_KEYS = Object.keys(SCENARIOS) as ScenarioKey[];

// A list widget returns documents of several kinds; the rows read their fields by name.
type Doc = EsBase & Record<string, unknown>;

/** The injects of a run that target assets directly: the group inject targets the asset group. */
const assetInjectsOf = (scenario: ScenarioKey) => SCENARIOS[scenario].filter(inject => inject !== 'group');

const targetsOf = (scenario: ScenarioKey): AssetKey[] => [...new Set(
  assetInjectsOf(scenario).flatMap(inject => [...INJECT_TARGETS[inject]]),
)];

/** What a widget shows, comparable between two readings: a number, the bars, or the listed ids. */
const readWidget = async (helpers: CustomDashboardApiHelpers, key: string, widgetId: string) => {
  if (key.endsWith('.number') || key === TARGETING_RED_WIDGET) {
    return helpers.count(widgetId);
  }
  if (key.endsWith('.breakdown')) {
    return (await helpers.series(widgetId))[0]?.data;
  }
  return (await helpers.entities(widgetId)).es_datas.map(doc => doc.base_id).toSorted();
};

test.describe('Dashboard matrix', () => {
  let admin: APIRequestContext;
  let fixture: DashboardMatrixFixture;
  const created = noneCreated();
  const requests = {} as Record<Viewer, APIRequestContext>;
  const dashboards = {} as Record<Viewer, CustomDashboardApiHelpers>;

  test.beforeAll(async ({ playwright, getMarkingDefinitionId }) => {
    // One to three minutes: the scheduler tick, then the indexing of what the agents report.
    test.setTimeout(600_000);
    admin = await newRequestContextAs(playwright, 'admin');
    fixture = await buildFixture(admin, getMarkingDefinitionId, `${Date.now()}`, { created });
    for (const reader of [...READERS, ...RBAC_READERS, ...GRANT_READERS]) {
      const { email, password } = readerLogin(reader, fixture.suffix);
      // eslint-disable-next-line no-await-in-loop
      requests[reader] = await newRequestContextForUser(playwright, email, password);
      dashboards[reader] = new CustomDashboardApiHelpers(requests[reader]);
    }
  });

  test.afterAll(async () => {
    await Promise.all(Object.values(requests).map(request => request.dispose()));
    if (!admin) {
      return;
    }
    try {
      const { failures } = await deleteFixture(admin, created);
      expect(failures, 'every object of the fixture should be deleted').toEqual([]);
    } finally {
      await admin.dispose();
    }
  });

  const widget = (entity: EntityKey, kind: 'list' | 'number' | 'breakdown') => fixture.widgets[widgetKey(entity, kind)];
  const assetId = (key: AssetKey) => fixture.assets[key].id;
  const assetKeyOf = (id: unknown) => (Object.keys(fixture.assets) as AssetKey[]).find(key => assetId(key) === id);

  // Named apart from the locator `count()` that playwright/prefer-to-have-count looks for.
  const numberOf = (reader: Viewer, widgetId: string) => dashboards[reader].count(widgetId);
  const docsOf = async (reader: Viewer, widgetId: string) =>
    (await dashboards[reader].entities(widgetId)).es_datas as Doc[];
  const idsOf = async (reader: Viewer, widgetId: string) =>
    (await docsOf(reader, widgetId)).map(doc => doc.base_id).toSorted();
  /** The bars of a breakdown: grouped value → height. */
  const barsOf = async (reader: Viewer, widgetId: string) => {
    const [series] = await dashboards[reader].series(widgetId);
    return Object.fromEntries((series?.data ?? []).map(bar => [bar.key, bar.value]));
  };
  /** The labels of a breakdown: grouped value → label. */
  const labelsOf = async (reader: Viewer, widgetId: string) => {
    const [series] = await dashboards[reader].series(widgetId);
    return Object.fromEntries((series?.data ?? []).map(bar => [bar.key, bar.label]));
  };
  /** The bars a reader should get: one per visible asset, keyed by asset id unless `keyOf` says otherwise. */
  const expectedBars = (reader: Reader, heights: Record<AssetKey, number>, keyOf: (key: AssetKey) => string = assetId) =>
    Object.fromEntries(VISIBLE[reader].map(key => [keyOf(key), heights[key]]));

  const allInjectIds = () => SCENARIO_KEYS.flatMap(scenario => Object.values(fixture.scenarios[scenario].injects)).toSorted();

  for (const reader of READERS) {
    test.describe(`as ${reader}`, () => {
      test('M1 asset list: the assets within the clearance', async () => {
        expect(await idsOf(reader, widget('asset', 'list'))).toEqual(VISIBLE[reader].map(assetId).toSorted());
      });

      test('M2 asset number', async () => {
        expect(await numberOf(reader, widget('asset', 'number'))).toBe(VISIBLE[reader].length);
      });

      test('M3 scenario list and number: a scenario is not hidden by its targets', async () => {
        expect(await idsOf(reader, widget('scenario', 'list')))
          .toEqual(SCENARIO_KEYS.map(scenario => fixture.scenarios[scenario].id).toSorted());
        expect(await numberOf(reader, widget('scenario', 'number'))).toBe(SCENARIO_KEYS.length);
      });

      test('M4 scenario targets: hidden assets stripped from the returned documents', async () => {
        const docs = await docsOf(reader, widget('scenario', 'list'));
        for (const scenario of SCENARIO_KEYS) {
          const doc = docs.find(d => d.base_id === fixture.scenarios[scenario].id);
          const expected = targetsOf(scenario).filter(key => VISIBLE[reader].includes(key)).map(assetId).toSorted();
          expect(((doc?.base_assets_side ?? []) as string[]).toSorted(), scenario).toEqual(expected);
        }
      });

      test('M5 scenario breakdown by asset: no bar for a hidden asset', async () => {
        expect(await barsOf(reader, widget('scenario', 'breakdown'))).toEqual(expectedBars(reader, {
          red: 2,
          green: 3,
          none: 2,
        }));
      });

      test('M6 scenarios targeting red: the filter sees the visible targets only', async () => {
        expect(await numberOf(reader, fixture.widgets[TARGETING_RED_WIDGET])).toBe(TOTALS[reader].targetingRed);
      });

      test('M7 simulation list, number and breakdown by asset', async () => {
        expect(await idsOf(reader, widget('simulation', 'list')))
          .toEqual(SCENARIO_KEYS.map(scenario => fixture.scenarios[scenario].simulationId).toSorted());
        expect(await numberOf(reader, widget('simulation', 'number'))).toBe(SCENARIO_KEYS.length);
        expect(await barsOf(reader, widget('simulation', 'breakdown'))).toEqual(expectedBars(reader, {
          red: 2,
          green: 3,
          none: 2,
        }));
      });

      test('M8 inject list and number: an inject is not hidden by its targets', async () => {
        expect(await idsOf(reader, widget('inject', 'list'))).toEqual(allInjectIds());
        expect(await numberOf(reader, widget('inject', 'number'))).toBe(10);
      });

      // Unskip with step 17 (#10688): today the list shows the stored status, EXECUTED for both readers.
      test.fixme('M8 inject status: the status the inject page shows the reader', async () => {
        const docs = await docsOf(reader, widget('inject', 'list'));
        const redInject = docs.find(doc => doc.base_id === fixture.scenarios.S1.injects.red);
        expect(redInject?.inject_status).toBe(RED_INJECT_STATUS[reader]);
      });

      test('M9 inject targets: hidden assets stripped, the group inject keeps its group', async () => {
        const docs = await docsOf(reader, widget('inject', 'list'));
        for (const scenario of SCENARIO_KEYS) {
          for (const inject of assetInjectsOf(scenario)) {
            const doc = docs.find(d => d.base_id === fixture.scenarios[scenario].injects[inject]);
            const expected = INJECT_TARGETS[inject].filter(key => VISIBLE[reader].includes(key)).map(assetId).toSorted();
            expect(((doc?.base_assets_side ?? []) as string[]).toSorted(), `${scenario} ${inject}`).toEqual(expected);
          }
        }
        const group = docs.find(d => d.base_id === fixture.scenarios.S1.injects.group);
        expect(group?.base_assets_side ?? []).toEqual([]);
        expect(group?.base_asset_groups_side).toEqual([fixture.assetGroup.id]);
      });

      test('M10 inject breakdown by asset', async () => {
        expect(await barsOf(reader, widget('inject', 'breakdown'))).toEqual(expectedBars(reader, {
          red: 4,
          green: 5,
          none: 4,
        }));
      });

      test('M11 expectation list and number: a row is hidden with its asset', async () => {
        const docs = await docsOf(reader, widget('expectation-inject', 'list'));
        const total = TOTALS[reader].expectations;
        expect(docs).toHaveLength(total);
        expect(docs.filter(doc => doc.base_asset_side && !VISIBLE[reader].includes(assetKeyOf(doc.base_asset_side) as AssetKey)))
          .toEqual([]);
        expect(await numberOf(reader, widget('expectation-inject', 'number'))).toBe(total);
      });

      test('M12 expectation breakdown by asset', async () => {
        expect(await barsOf(reader, widget('expectation-inject', 'breakdown'))).toEqual(expectedBars(reader, {
          red: 5,
          green: 6,
          none: 5,
        }));
      });

      test('M13 finding list: a finding is hidden with its endpoint', async () => {
        const docs = await docsOf(reader, widget('finding', 'list'));
        const expected = SCENARIO_KEYS.flatMap(scenario => targetsOf(scenario)
          .filter(key => VISIBLE[reader].includes(key))
          .map(key => cveOf(scenario, key)));
        expect(docs.map(doc => doc.finding_value).toSorted()).toEqual(expected.toSorted());
      });

      test('M14 finding number and breakdown by asset', async () => {
        expect(await numberOf(reader, widget('finding', 'number'))).toBe(TOTALS[reader].findings);
        expect(await barsOf(reader, widget('finding', 'breakdown'))).toEqual(expectedBars(reader, {
          red: 2,
          green: 3,
          none: 2,
        }));
      });

      test('M15 vulnerable endpoint list: one row per endpoint and run', async () => {
        const docs = await docsOf(reader, widget('vulnerable-endpoint', 'list'));
        const expected = SCENARIO_KEYS.flatMap(scenario => targetsOf(scenario)
          .filter(key => VISIBLE[reader].includes(key))
          .map(key => fixture.assets[key].name));
        expect(docs.map(doc => doc.vulnerable_endpoint_hostname).toSorted()).toEqual(expected.toSorted());
      });

      test('M15b vulnerable endpoint breakdown by hostname', async () => {
        expect(await barsOf(reader, widget('vulnerable-endpoint', 'breakdown'))).toEqual(expectedBars(reader, {
          red: 2,
          green: 3,
          none: 2,
        }, key => fixture.assets[key].name));
      });

      test('M16 vulnerable endpoint number', async () => {
        expect(await numberOf(reader, widget('vulnerable-endpoint', 'number'))).toBe(TOTALS[reader].vulnerableEndpoints);
      });

      test('M17 SIM1 Statistics tab: the same values as the custom dashboard', async () => {
        const tab = new CustomDashboardApiHelpers(requests[reader], fixture.scenarios.S1.simulationId);
        for (const [key, widgetId] of Object.entries(fixture.widgets)) {
          // eslint-disable-next-line no-await-in-loop
          const [onTab, onDashboard] = await Promise.all([tab, dashboards[reader]].map(helpers => readWidget(helpers, key, widgetId)));
          expect(onTab, key).toEqual(onDashboard);
        }
      });

      test('M19 asset group expectations: a row is hidden with its asset, also under a group', async () => {
        const docs = await docsOf(reader, fixture.widgets[GROUP_EXPECTATIONS_WIDGET]);
        // The group row, with no asset, is M20's.
        const rows = docs.filter(doc => doc.base_asset_side)
          .map(doc => `${assetKeyOf(doc.base_asset_side)} ${doc.inject_expectation_status}`);
        expect(rows.toSorted()).toEqual(VISIBLE[reader].map(key => `${key} ${GROUP_INJECT_RESULT[key]}`).toSorted());
      });

      // Unskip with step 16 (#10687): today both readers get the stored verdict, FAILED 0.
      test.fixme('M20 asset group expectations: the group row follows what the reader sees', async () => {
        const docs = await docsOf(reader, fixture.widgets[GROUP_EXPECTATIONS_WIDGET]);
        const groupRows = docs.filter(doc => !doc.base_asset_side)
          .map(doc => [doc.inject_expectation_status, doc.inject_expectation_score]);
        expect(groupRows).toEqual(GROUP_ROWS[reader]);
      });
    });
  }

  for (const reader of RBAC_READERS) {
    test.describe(`as ${reader}`, () => {
      test('R1 asset list and number: needs ACCESS_ASSETS', async () => {
        expect(await idsOf(reader, widget('asset', 'list'))).toEqual(RBAC[reader].assets.map(assetId).toSorted());
        expect(await numberOf(reader, widget('asset', 'number'))).toBe(RBAC[reader].assets.length);
      });

      test('R2 scenario, simulation and inject lists: as green', async () => {
        expect(await idsOf(reader, widget('scenario', 'list')))
          .toEqual(SCENARIO_KEYS.map(scenario => fixture.scenarios[scenario].id).toSorted());
        expect(await idsOf(reader, widget('simulation', 'list')))
          .toEqual(SCENARIO_KEYS.map(scenario => fixture.scenarios[scenario].simulationId).toSorted());
        expect(await idsOf(reader, widget('inject', 'list'))).toEqual(allInjectIds());
      });

      test('R3 scenario breakdown by asset: the bars of green', async () => {
        expect(await barsOf(reader, widget('scenario', 'breakdown'))).toEqual(expectedBars('green', {
          red: 2,
          green: 3,
          none: 2,
        }));
      });

      test('R4 expectation list and number: as green', async () => {
        expect(await docsOf(reader, widget('expectation-inject', 'list'))).toHaveLength(TOTALS.green.expectations);
        expect(await numberOf(reader, widget('expectation-inject', 'number'))).toBe(TOTALS.green.expectations);
      });

      test('R5 finding list and number: needs ACCESS_FINDINGS', async () => {
        const expected = SCENARIO_KEYS.flatMap(scenario => targetsOf(scenario)
          .filter(key => RBAC[reader].findingsOf.includes(key))
          .map(key => cveOf(scenario, key)));
        const docs = await docsOf(reader, widget('finding', 'list'));
        expect(docs.map(doc => doc.finding_value).toSorted()).toEqual(expected.toSorted());
        expect(await numberOf(reader, widget('finding', 'number'))).toBe(expected.length);
      });

      test('R6 vulnerable endpoint list and number: needs ACCESS_ASSETS and ACCESS_FINDINGS', async () => {
        expect(await docsOf(reader, widget('vulnerable-endpoint', 'list'))).toEqual([]);
        expect(await numberOf(reader, widget('vulnerable-endpoint', 'number'))).toBe(0);
      });
    });
  }

  /** The asset names, keyed by asset id: the labels R3 expects on the bars of green. */
  const assetNameLabels = () => Object.fromEntries(VISIBLE.green.map(key => [assetId(key), fixture.assets[key].name]));

  test('R3 scenario breakdown by asset: labelled with the asset names, as green-no-findings', async () => {
    expect(await labelsOf('green-no-findings', widget('scenario', 'breakdown'))).toEqual(assetNameLabels());
  });

  // Unskip with step 14 (#10685): today both bars are labelled "deleted" for a reader without ACCESS_ASSETS.
  test.fixme('R3 scenario breakdown by asset: labelled with the asset names, as green-no-assets', async () => {
    expect(await labelsOf('green-no-assets', widget('scenario', 'breakdown'))).toEqual(assetNameLabels());
  });

  const grantedScenarioIds = () => [fixture.scenarios.S1.id, fixture.scenarios.S2.id].toSorted();
  /** The S1 run's assets a granted reader sees: SIM1 is the only granted simulation. */
  const sim1AssetsOf = (reader: GrantReader) => targetsOf('S1').filter(key => VISIBLE[CLEARANCE_OF[reader]].includes(key));

  for (const reader of GRANT_READERS) {
    test.describe(`as ${reader}`, () => {
      test('G1 scenario list and number: a scenario is read through its own grant', async () => {
        expect(await idsOf(reader, widget('scenario', 'list'))).toEqual(grantedScenarioIds());
        expect(await numberOf(reader, widget('scenario', 'number'))).toBe(2);
      });

      test('G2 simulation list and number: SIM1 only, granted at its launch', async () => {
        expect(await idsOf(reader, widget('simulation', 'list'))).toEqual([fixture.scenarios.S1.simulationId]);
        expect(await numberOf(reader, widget('simulation', 'number'))).toBe(1);
      });

      test('G3 inject list and number: the injects of SIM1, never those of its scenario', async () => {
        const sim1Injects = Object.values(fixture.scenarios.S1.injects);
        expect(await idsOf(reader, widget('inject', 'list'))).toEqual(sim1Injects.toSorted());
        expect(await numberOf(reader, widget('inject', 'number'))).toBe(sim1Injects.length);
      });

      test('G4 expectation number: grant and marking', async () => {
        expect(await numberOf(reader, widget('expectation-inject', 'number'))).toBe(GRANTED_EXPECTATIONS[reader]);
      });

      test('G5 finding list: grant and marking', async () => {
        const docs = await docsOf(reader, widget('finding', 'list'));
        expect(docs.map(doc => doc.finding_value).toSorted())
          .toEqual(sim1AssetsOf(reader).map(key => cveOf('S1', key)).toSorted());
      });

      test('G6 vulnerable endpoint list: grant and marking', async () => {
        const docs = await docsOf(reader, widget('vulnerable-endpoint', 'list'));
        expect(docs.map(doc => doc.vulnerable_endpoint_hostname).toSorted())
          .toEqual(sim1AssetsOf(reader).map(key => fixture.assets[key].name).toSorted());
      });

      test('G7 asset list: assets are not grant-managed', async () => {
        expect(await idsOf(reader, widget('asset', 'list')))
          .toEqual(VISIBLE[CLEARANCE_OF[reader]].map(assetId).toSorted());
      });

      // Unskip with step 13 (#10684): today an asset carries the ids of every run it took part in.
      test.fixme('G9 asset list: an asset carries only the ids the reader can open', async () => {
        const findingIds = await idsOf(reader, widget('finding', 'list'));
        const docs = await docsOf(reader, widget('asset', 'list'));
        for (const doc of docs) {
          const name = String(doc.base_representative);
          expect(((doc.base_simulation_side ?? []) as string[]).filter(id => id !== fixture.scenarios.S1.simulationId), name)
            .toEqual([]);
          expect(((doc.base_scenario_side ?? []) as string[]).filter(id => !grantedScenarioIds().includes(id)), name)
            .toEqual([]);
          expect(((doc.base_findings_side ?? []) as string[]).filter(id => !findingIds.includes(id)), name).toEqual([]);
        }
      });
    });
  }

  test('G8 revoking the SIM1 grant: S1 still granted, SIM1 and its documents gone', async () => {
    // Arrange
    const groups = new GroupApiHelpers(admin);
    for (const reader of GRANT_READERS) {
      const { groupId } = fixture.readers[reader];
      // eslint-disable-next-line no-await-in-loop
      await groups.deleteGrant(await groups.findGrant(groupId, fixture.scenarios.S1.simulationId));
    }

    for (const reader of GRANT_READERS) {
      // Act
      // eslint-disable-next-line no-await-in-loop
      const [scenarios, simulations, injects, expectations, findings, vulnerableEndpoints] = await Promise.all([
        idsOf(reader, widget('scenario', 'list')),
        idsOf(reader, widget('simulation', 'list')),
        idsOf(reader, widget('inject', 'list')),
        numberOf(reader, widget('expectation-inject', 'number')),
        idsOf(reader, widget('finding', 'list')),
        idsOf(reader, widget('vulnerable-endpoint', 'list')),
      ]);

      // Assert
      // No poll: the grants are read on every call. A scenario grant never opens its simulation.
      expect(scenarios, reader).toEqual(grantedScenarioIds());
      expect([simulations, injects, expectations, findings, vulnerableEndpoints], reader).toEqual([[], [], 0, [], []]);
    }
  });

  // Last: it changes a marking of the fixture.
  test('M18 re-marking: once none is marked TLP:RED, green loses it at once, red does not', async ({ getMarkingDefinitionId }) => {
    // Arrange
    await new EndpointsApiHelpers(admin).replaceMarkings([assetId('none')], [getMarkingDefinitionId(MARKINGS.red)]);

    // Act
    const read = (reader: Reader) => Promise.all((['asset', 'expectation-inject', 'finding', 'vulnerable-endpoint'] as const)
      .map(entity => dashboards[reader].count(widget(entity, 'number'))));

    // Assert
    // No poll: the scope is resolved on every call, so the change shows on the next read.
    expect(await read('red')).toEqual([3, 17, 7, 7]);
    expect(await read('green')).toEqual([1, 7, 3, 3]);
  });
});
