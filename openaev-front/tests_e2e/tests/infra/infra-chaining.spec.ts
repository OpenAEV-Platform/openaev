import { type APIRequestContext, expect, type Page, type Response } from '@playwright/test';

import { type AttackPathDTO } from '../../../src/utils/api-types';
import ScenarioApiHelpers from '../../api-helpers/ScenarioApiHelpers';
import { test } from '../../fixtures';
import ThreatArsenalHelper from '../../model/threat-arsenals/ThreatArsenalHelper';
import { installAgent, waitForRegisteredAgent } from '../../utils/agent';
import deployAndStartInjector from '../../utils/injector';
import { tenantApiPath, tenantUrl } from '../../utils/url';

const NMAP_TCP_CONNECT_SCAN = 'Nmap - TCP Connect Scan';

// The creation drawer only renders its form once an engine card is picked, and
// chaining is gated behind Enterprise Edition. Creating the scenario over the
// API keeps this suite focused on the chaining behaviour it actually asserts.
const openChainedScenario = async (page: Page, request: APIRequestContext, name: string): Promise<void> => {
  const scenario = await new ScenarioApiHelpers(request).createScenario(name, true);
  expect(scenario.scenario_id, `Scenario "${name}" was not created`).toBeTruthy();
  await page.goto(tenantUrl(`/admin/scenarios/${scenario.scenario_id}`));
  await expect(page.getByRole('tab', {
    name: 'Logic',
    exact: true,
  })).toBeVisible();
};

// The library's Select ties its label to the combobox, so the field resolves by
// its accessible name; the MUI form-control wrapper it used to sit in is gone.
const conditionSelect = (page: Page, label: string) => page
  .getByRole('combobox', {
    name: label,
    exact: true,
  });

// Waiting for the option to go tells the next click the list has closed over
// the field it is aimed at.
const selectOption = async (page: Page, label: string, option: string): Promise<void> => {
  await conditionSelect(page, label).click();
  const item = page.getByRole('option', {
    name: option,
    exact: true,
  });
  await item.click();
  await expect(item).toBeHidden();
};

const attackPathNode = (page: Page, label: string) => page
  .getByTestId('attack-path-node')
  .filter({ hasText: label })
  .first();

const expectPayloadOutput = async (page: Page, payloadName: string, output: string): Promise<void> => {
  await attackPathNode(page, payloadName).click();
  const execution = page.getByRole('button', { name: new RegExp(payloadName, 'i') }).last();
  await expect(execution).toBeVisible({ timeout: 10_000 });
  await execution.click();
  await page.getByRole('tab', {
    name: 'Terminal view',
    exact: true,
  }).click();
  await expect(page.getByText(output).filter({ visible: true }).first()).toBeVisible({ timeout: 10_000 });
  await page.locator('button[role="tab"]').filter({ hasText: /^Findings$/ }).click();
  await expect(page.getByTestId('finding-row').filter({ hasText: output }).first()).toBeVisible({ timeout: 10_000 });
};

const addEndpointToScope = async (page: Page, hostname: string): Promise<void> => {
  await page.getByRole('tab', {
    name: 'Scope',
    exact: true,
  }).click();
  await expect(page.getByText('Allow list', { exact: true })).toBeVisible();
  await page.getByRole('button', {
    name: 'Define',
    exact: true,
  }).first().click();
  await page.getByRole('tab', {
    name: 'Assets',
    exact: true,
  }).click();

  const endpoint = page.getByRole('button', { name: new RegExp(hostname, 'i') }).first();
  await expect(endpoint).toBeVisible();
  await endpoint.click();
  await page.getByRole('button', {
    name: 'Define scope',
    exact: true,
  }).click();
  await expect(page.getByText(hostname, { exact: true }).first()).toBeVisible();
};

// Saving an action posts the step, then closes the drawer. The drawer is modal, so
// the canvas behind it (and its "Add component" button) stays out of the
// accessibility tree until the save has settled. Waiting on the contract load,
// the step response and the drawer title makes the helper fail on the save
// itself instead of on a button that is merely hidden behind the drawer.
const saveActionStep = async (page: Page): Promise<void> => {
  await expect(page.getByText('Loading contract fields...', { exact: true })).toBeHidden();
  const isStepCreation = (response: Response): boolean => response.request().method() === 'POST' && new URL(response.url()).pathname.endsWith('/steps');
  const saveResponse = page.waitForResponse(isStepCreation);
  await page.getByRole('button', {
    name: 'Save',
    exact: true,
  }).click();
  const response = await saveResponse;
  expect(response.ok(), `Saving the action step answered ${response.status()}`).toBeTruthy();
  await expect(page.getByText('Configure action', { exact: true })).toBeHidden();
  await expect(page.getByRole('button', {
    name: 'Add component',
    exact: true,
  })).toBeVisible();
};

const addPayloadAction = async (page: Page, payloadName: string): Promise<void> => {
  await page.getByRole('button', {
    name: 'Add component',
    exact: true,
  }).click();
  await page.getByRole('button', { name: /^Action\s/ }).click();
  await page.getByText(payloadName, { exact: true }).click();
  await saveActionStep(page);
};

const addTextTrigger = async (page: Page, name: string, value: string): Promise<void> => {
  await page.getByRole('button', {
    name: 'Add component',
    exact: true,
  }).click();
  await page.getByRole('button', { name: /^Event\s/ }).click();
  // The field is required, so its accessible name carries a trailing asterisk.
  await page.locator('[name="event_name"]').fill(name);
  await selectOption(page, 'Field to Check', 'Text');
  await selectOption(page, 'Operator', 'Equals');
  await page.getByLabel('Expected Value', { exact: true }).fill(value);
  await page.getByRole('button', {
    name: 'Add event',
    exact: true,
  }).click();
  await expect(page.getByText(name, { exact: true }).first()).toBeVisible();
};

const addPayloadActionGatedByTrigger = async (page: Page, payloadName: string): Promise<void> => {
  await page.getByRole('button', {
    name: 'Add an action gated by this trigger',
    exact: true,
  }).click();
  await page.getByText(payloadName, { exact: true }).click();
  await saveActionStep(page);
};

const addNmapAction = async (page: Page, hostname: string): Promise<void> => {
  await page.getByRole('button', {
    name: 'Add component',
    exact: true,
  }).click();
  await page.getByRole('button', { name: /^Action\s/ }).click();
  await page.getByText(NMAP_TCP_CONNECT_SCAN, { exact: true }).click();
  await expect(page.getByText('Initial Target', { exact: true })).toBeVisible();
  await expect(page.getByText(hostname, { exact: true }).first()).toBeVisible();
  await saveActionStep(page);
};

const launchScenario = async (page: Page): Promise<string> => {
  await page.getByRole('button', {
    name: 'Normal',
    exact: true,
  }).first().click();
  // The catalogue preview launches through the launch check drawer, otherwise through a confirm dialog.
  await page.getByRole('dialog').getByRole('button', { name: /^(Confirm|Launch now|Launch anyway)$/ }).click();
  await page.waitForURL(/\/admin\/simulations\/[0-9a-f-]+\/attack-path$/);
  return page.url();
};

test.describe.serial('Infrastructure - chaining', () => {
  const skipInCiWithoutLicense = Boolean(process.env.CI) && !process.env.OPENAEV_APPLICATION_LICENSE;
  if (skipInCiWithoutLicense) {
    return;
  }

  let hostname: string;
  let platform: string;
  const runId = Date.now();
  // Kept out of the payload names: a token embedded in a name also shows up in
  // headings, edge labels and tooltips, which would make the assertions pass
  // without the command ever running.
  const sourceToken = `chainsrc${runId}`;
  const resultToken = `chainres${runId}`;
  const sourcePayloadName = `E2E Chain Source ${runId}`;
  const resultPayloadName = `E2E Chain Result ${runId}`;
  const scenarioName = `E2E Infra Chaining ${runId}`;
  const triggerName = `Source output received ${runId}`;

  test.beforeAll(async ({ browser }) => {
    const installedAgent = await installAgent(browser);
    hostname = installedAgent.hostname;
    platform = installedAgent.platform;
  });

  test('chains source action output through a matching event to a second action', async ({ page, request }) => {
    await waitForRegisteredAgent(page, hostname);
    const threatArsenalHelper = new ThreatArsenalHelper(page);
    await threatArsenalHelper.createCommandLinePayload({
      name: sourcePayloadName,
      command: `echo ${sourceToken}`,
      platform,
      textOutput: {
        name: 'Source token',
        key: 'source_token',
        rule: `(${sourceToken})`,
      },
    });
    await threatArsenalHelper.createCommandLinePayload({
      name: resultPayloadName,
      command: `echo ${resultToken}`,
      platform,
      textOutput: {
        name: 'Result token',
        key: 'result_token',
        rule: `(${resultToken})`,
      },
    });

    await openChainedScenario(page, request, scenarioName);
    await addEndpointToScope(page, hostname);
    await page.getByRole('tab', {
      name: 'Logic',
      exact: true,
    }).click();
    await addPayloadAction(page, sourcePayloadName);
    await addTextTrigger(page, triggerName, sourceToken);
    await addPayloadActionGatedByTrigger(page, resultPayloadName);
    const simulationUrl = await launchScenario(page);
    const simulationId = new URL(simulationUrl).pathname.split('/').at(-2);

    await expect(async () => {
      await page.goto(simulationUrl);

      // Node cards sit above the connector SVG, whose edge labels repeat the same
      // names and would swallow the click.
      const target = attackPathNode(page, hostname);
      const sourceAction = attackPathNode(page, sourcePayloadName);
      const resultAction = attackPathNode(page, resultPayloadName);
      await expect(target).toBeVisible({ timeout: 10_000 });
      await expect(sourceAction).toBeVisible({ timeout: 10_000 });
      await expect(resultAction).toBeVisible({ timeout: 10_000 });

      await expectPayloadOutput(page, sourcePayloadName, sourceToken);
      await expectPayloadOutput(page, resultPayloadName, resultToken);

      const graphResponse = await request.get(tenantApiPath(`/api/attack-path/simulations/${simulationId}/graph?mode=full`));
      await expect(graphResponse).toBeOK();
      const graph: AttackPathDTO = await graphResponse.json();
      const resultExecution = graph.attackPathExecutions?.find(execution => execution.payloadName === resultPayloadName);
      expect(resultExecution, 'The follow-up action must have an execution record').toBeDefined();
      expect(resultExecution?.consumedFindingKeys, 'The follow-up must consume source output through the matching event').toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            eventName: triggerName,
            keyType: 'text',
            operator: 'EQ',
            value: sourceToken,
            matchedFindingIds: expect.arrayContaining([expect.any(String)]),
          }),
        ]),
      );

      await target.click();
      await expect(page.getByTitle(sourceToken, { exact: true })).toBeVisible({ timeout: 10_000 });
      await expect(page.getByTitle(resultToken, { exact: true })).toBeVisible({ timeout: 10_000 });
    }).toPass({
      intervals: [10_000],
      timeout: 180_000,
    });
  });

  test('runs Nmap against the scoped agent endpoint and displays scan findings', async ({ page, request }) => {
    await waitForRegisteredAgent(page, hostname);
    const nmapInjectorName = `E2E Nmap ${Date.now()}`;
    const nmapScenarioName = `E2E Nmap Chaining ${Date.now()}`;

    await deployAndStartInjector(page, {
      connectorTitle: 'Nmap',
      displayName: nmapInjectorName,
    });
    await openChainedScenario(page, request, nmapScenarioName);
    await addEndpointToScope(page, hostname);
    await page.getByRole('tab', {
      name: 'Logic',
      exact: true,
    }).click();
    await addNmapAction(page, hostname);
    const simulationUrl = await launchScenario(page);

    await expect(async () => {
      await page.goto(simulationUrl);

      const target = attackPathNode(page, hostname);
      const nmapAction = attackPathNode(page, NMAP_TCP_CONNECT_SCAN);
      await expect(target).toBeVisible({ timeout: 10_000 });
      await expect(nmapAction).toBeVisible({ timeout: 10_000 });

      await nmapAction.click();
      const execution = page.getByRole('button', { name: new RegExp(NMAP_TCP_CONNECT_SCAN, 'i') }).last();
      await expect(execution).toBeVisible({ timeout: 10_000 });
      await execution.click();
      // The tab is labelled after its content: a reconstructed command renders a
      // terminal, otherwise the injector's raw execution traces.
      await page.getByRole('tab', { name: /^(Terminal view|Execution details)$/ }).click();
      // The Nmap injector no longer logs its command line, so the reconstructed command falls back to its
      // first trace ("nmap scan started"); accept both until the injector logs the command again.
      await expect(page.getByText(/nmap\s+(-Pn\s+-sT|scan started)/i).first()).toBeVisible({ timeout: 10_000 });

      // "Findings" names two tabs: the simulation's nav link and the execution
      // panel's own tab, which is the one holding this action's results.
      await page.locator('button[role="tab"]').filter({ hasText: /^Findings$/ }).click();
      // Scoped to the row so it cannot pass on the "port" inside "Report";
      // the type renders as "Ports scan" (ContractOutputElementType.portscan).
      const findingRow = page.getByTestId('finding-row').first();
      await expect(findingRow).toBeVisible({ timeout: 10_000 });
      await expect(findingRow).toContainText(/port/i);
    }).toPass({
      intervals: [10_000],
      timeout: 180_000,
    });
  });
});
