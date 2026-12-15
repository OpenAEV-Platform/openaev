import { type APIRequestContext, expect } from '@playwright/test';

import ScenarioApiHelpers from '../../api-helpers/ScenarioApiHelpers';
import SecurityCoverageApiHelpers from '../../api-helpers/SecurityCoverageApiHelpers';
import { test } from '../../fixtures';
import { disableAnimations } from '../../utils/animations';
import { tenantApiPath, tenantUrl } from '../../utils/url';

const RULE_LABEL = 'Require SOC approval for scenarios from OpenCTI Security Coverages';
const AWAITING_APPROVAL = 'Awaiting approval';

// The rule is a setting of the default tenant: the tests change it one after the other.
test.describe.configure({ mode: 'serial' });

test.describe('Scenario - SOC approval of scenarios from OpenCTI Security Coverages', () => {
  const createdScenarios: string[] = [];

  const importCoverage = async (coverages: SecurityCoverageApiHelpers, options: {
    coverageId?: string;
    manual?: boolean;
  } = {}) => {
    const imported = await coverages.importCoverage({
      ...options,
      name: `SOC approval e2e ${Date.now()}-${Math.random()}`,
    });
    createdScenarios.push(imported.scenarioId);
    return imported;
  };

  const readScenario = async (request: APIRequestContext, scenarioId: string) => {
    const response = await request.get(tenantApiPath(`/api/scenarios/${scenarioId}`));
    expect(response.ok()).toBeTruthy();
    return response.json();
  };

  test.afterAll(async ({ request }) => {
    await new SecurityCoverageApiHelpers(request).setSocApproval(false);
    const scenarios = new ScenarioApiHelpers(request);
    await Promise.all(createdScenarios.map(id => scenarios.deleteScenario(id)));
  });

  test.describe('Settings page (chunk 2)', () => {
    test('should save the rule when the toggle changes', async ({ page, request }) => {
      // Arrange
      await new SecurityCoverageApiHelpers(request).setSocApproval(false);
      await disableAnimations(page);
      await page.goto(tenantUrl('/admin/settings/customization/security_coverage'));
      const toggle = page.getByRole('switch', {
        name: RULE_LABEL,
        exact: true,
      });
      await expect(toggle).not.toBeChecked();

      // Act
      await toggle.click();
      await expect(toggle).toBeEnabled();
      await page.reload();

      // Assert
      await expect(page.getByRole('switch', {
        name: RULE_LABEL,
        exact: true,
      })).toBeChecked();
    });

    test('should reach the page from the customization menu', async ({ page }) => {
      // Arrange
      await page.goto(tenantUrl('/admin/settings/customization/notifiers'));

      // Act
      await page.getByRole('menuitem', {
        name: 'Security Coverage',
        exact: true,
      }).click();

      // Assert
      await expect(page).toHaveURL(/\/admin\/settings\/customization\/security_coverage$/);
      await expect(page.getByRole('switch', {
        name: RULE_LABEL,
        exact: true,
      })).toBeVisible();
    });
  });

  test.describe('Creation of a scenario from a coverage (chunk 3)', () => {
    test('should create an automatic coverage awaiting approval, with its schedule, when the rule is ON', async ({ request }) => {
      // Arrange
      const coverages = new SecurityCoverageApiHelpers(request);
      await coverages.setSocApproval(true);

      // Act
      const { scenarioId } = await importCoverage(coverages);

      // Assert
      const scenario = await readScenario(request, scenarioId);
      expect(scenario.scenario_awaiting_approval).toBe(true);
      expect(scenario.scenario_recurrence).toBeTruthy();
    });

    for (const { title, rule, manual } of [
      {
        title: 'an automatic coverage when the rule is OFF',
        rule: false,
        manual: false,
      },
      {
        title: 'a manual coverage when the rule is ON',
        rule: true,
        manual: true,
      },
    ]) {
      test(`should not wait for ${title}`, async ({ request }) => {
        // Arrange
        const coverages = new SecurityCoverageApiHelpers(request);
        await coverages.setSocApproval(rule);

        // Act
        const { scenarioId } = await importCoverage(coverages, { manual });

        // Assert
        expect((await readScenario(request, scenarioId)).scenario_awaiting_approval).toBe(false);
      });
    }

    test('should keep a scenario waiting when OpenCTI updates its coverage after the rule is turned OFF', async ({ request }) => {
      // Arrange
      const coverages = new SecurityCoverageApiHelpers(request);
      await coverages.setSocApproval(true);
      const { coverageId, scenarioId } = await importCoverage(coverages);
      const before = await readScenario(request, scenarioId);
      await coverages.setSocApproval(false);

      // Act
      const updated = await coverages.importCoverage({
        coverageId,
        name: before.scenario_name,
      });

      // Assert
      expect(updated.scenarioId).toBe(scenarioId);
      const after = await readScenario(request, scenarioId);
      expect(after.scenario_awaiting_approval).toBe(true);
      expect(after.scenario_recurrence_start).toBe(before.scenario_recurrence_start);
    });
  });

  test.describe('Awaiting approval chip and Launch (chunk 4)', () => {
    test('should show the waiting scenario in the list and its header', async ({ page, request }) => {
      // Arrange
      const coverages = new SecurityCoverageApiHelpers(request);
      await coverages.setSocApproval(true);
      const { scenarioId } = await importCoverage(coverages);
      const { scenario_name: name } = await readScenario(request, scenarioId);
      await disableAnimations(page);

      // Act
      await page.goto(tenantUrl('/admin/scenarios'));
      await page.getByPlaceholder('Search these results...').fill(name);

      // Assert
      await expect(page.getByText(AWAITING_APPROVAL, { exact: true }).first()).toBeVisible();
      await page.goto(tenantUrl(`/admin/scenarios/${scenarioId}`));
      await expect(page.getByText(AWAITING_APPROVAL, { exact: true })).toBeVisible();
    });

    test('should approve the scenario by its Launch and start its schedule from the Launch', async ({ page, request }) => {
      // Arrange
      const coverages = new SecurityCoverageApiHelpers(request);
      await coverages.setSocApproval(true);
      const { scenarioId } = await importCoverage(coverages);
      const before = await readScenario(request, scenarioId);
      await disableAnimations(page);
      await page.goto(tenantUrl(`/admin/scenarios/${scenarioId}`));
      await expect(page.getByText(AWAITING_APPROVAL, { exact: true })).toBeVisible();

      // Act
      await page.getByRole('button', {
        name: 'Launch',
        exact: true,
      }).click();
      await page.getByRole('button', { name: /^Launch (now|anyway)$/ }).click();
      await expect(page).toHaveURL(/\/admin\/simulations\//);

      // Assert
      const after = await readScenario(request, scenarioId);
      expect(after.scenario_awaiting_approval).toBe(false);
      // An import plans its first run two minutes ahead: launched before it, the schedule starts earlier.
      // Compared with each other, not with this machine's clock: the backend reads the dates in its own time zone.
      expect(Date.parse(after.scenario_recurrence_start)).toBeLessThan(Date.parse(before.scenario_recurrence_start));
      expect(Date.parse(after.scenario_recurrence_end) - Date.parse(after.scenario_recurrence_start))
        .toBe(Date.parse(before.scenario_recurrence_end) - Date.parse(before.scenario_recurrence_start));
      await page.goto(tenantUrl(`/admin/scenarios/${scenarioId}`));
      await expect(page.getByText('Scheduled', { exact: true })).toBeVisible();
      await expect(page.getByText(AWAITING_APPROVAL, { exact: true })).toHaveCount(0);
    });
  });
});
