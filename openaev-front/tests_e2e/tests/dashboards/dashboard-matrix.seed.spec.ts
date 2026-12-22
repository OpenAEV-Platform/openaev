import * as fs from 'node:fs';
import path from 'node:path';

import { test } from '../../fixtures';
import { newRequestContextAs } from '../../utils/auth';
import { buildFixture, type CreatedIds, deleteFixture, fixtureSummary, MANUAL_SUFFIX, noneCreated } from '../../utils/dashboardMatrix';
import appUrl from '../../utils/url';

// Seeds the dashboard matrix fixture for manual checks and keeps it in the database. Never runs in CI:
// SEED_DASHBOARD_MATRIX=1 yarn playwright test --project=setup --project=chromium tests_e2e/tests/dashboards/dashboard-matrix.seed.spec.ts
// SEED_DASHBOARD_MATRIX=clean deletes the previous fixture and builds nothing.
const MODE = process.env.SEED_DASHBOARD_MATRIX;
const SUFFIX = MANUAL_SUFFIX;
// Every id the seeds created and did not delete yet, saved after each creation: the next seed deletes them first,
// even after a seed stopped halfway.
const STATE_FILE = path.join('tests_e2e', '.fixtures', `dashboard-matrix-${SUFFIX}.json`);

const save = (created: CreatedIds) => {
  fs.mkdirSync(path.dirname(STATE_FILE), { recursive: true });
  fs.writeFileSync(STATE_FILE, JSON.stringify(created, null, 2));
};

// eslint-disable-next-line no-console -- the seed's output is for the person running it
const log = (message: string) => console.log(`[seed] ${message}`);

test.describe('Dashboard matrix - seed', () => {
  // eslint-disable-next-line playwright/no-skipped-test -- opt-in seed, not a disabled test
  test.skip(!MODE, 'seeds data for manual checks: set SEED_DASHBOARD_MATRIX=1 (or =clean)');

  // eslint-disable-next-line playwright/expect-expect -- a seed, its checks are in buildFixture
  test('seeds the fixture', async ({ playwright, getMarkingDefinitionId }) => {
    test.setTimeout(600_000);
    const admin = await newRequestContextAs(playwright, 'admin');
    try {
      // eslint-disable-next-line playwright/no-conditional-in-test
      if (fs.existsSync(STATE_FILE)) {
        log('deleting the previous fixture');
        // Merged with an empty set: a file written before a kind of id was tracked lacks its key.
        const previous: CreatedIds = {
          ...noneCreated(),
          ...JSON.parse(fs.readFileSync(STATE_FILE, 'utf-8')),
        };
        const { left, failures } = await deleteFixture(admin, previous);
        // What could not be deleted stays in the state file, for the next clean.
        save(left);
        // eslint-disable-next-line playwright/no-conditional-in-test
        if (failures.length > 0) {
          throw new Error(`The previous fixture is not fully deleted, its ids stay in ${STATE_FILE}:\n${failures.join('\n')}`);
        }
      }
      // eslint-disable-next-line playwright/no-conditional-in-test
      if (MODE === 'clean') {
        log('done: nothing left');
        return;
      }
      const fixture = await buildFixture(admin, getMarkingDefinitionId, SUFFIX, {
        onCreated: save,
        log,
      });
      log(`done\n${fixtureSummary(fixture, appUrl())}`);
    } finally {
      await admin.dispose();
    }
  });
});
