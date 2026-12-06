import { type Locator, type Page } from '@playwright/test';

import { tenantUrl } from '../../utils/url';

class SimulationPage {
  readonly page: Page;
  readonly targetListContainer: Locator;
  readonly endpointTracesContainer: Locator;

  constructor(page: Page) {
    this.page = page;
    this.targetListContainer = page.getByTestId('target-list-section');
    this.endpointTracesContainer = page.getByTestId('endpoint-traces-container');
  }

  async gotoInject(simulationId: string, injectId: string) {
    await this.page.goto(tenantUrl(`/admin/simulations/${simulationId}/injects/${injectId}`));
  }

  getAssetByName(name: string): Locator {
    return this.targetListContainer.getByRole('button').filter({ hasText: name });
  }
}

export default SimulationPage;
