import { type APIRequestContext } from '@playwright/test';

import { type InjectInput, type InjectOutput, type ScenarioLaunchOutput } from '../../src/utils/api-types';
import { tenantApiPath } from '../utils/url';

class ScenarioApiHelpers {
  readonly scenarioUri = tenantApiPath('/api/scenarios');
  constructor(private request: APIRequestContext) {}

  async createScenario(name?: string, isChaining = false) {
    const response = await this.request.post(this.scenarioUri, {
      data: {
        scenario_name: name || `Scenario test e2e ${Date.now()}`,
        scenario_is_chaining: isChaining,
        scenario_category: 'attack-scenario',
        scenario_main_focus: 'incident-response',
        scenario_severity: 'high',
        scenario_subtitle: '',
        scenario_description: '',
        scenario_tags: [],
        scenario_external_reference: '',
        scenario_external_url: '',
        scenario_mails_reply_to: ['openaev-dev@test.io'],
        scenario_message_header: 'SIMULATION HEADER',
        scenario_message_footer: 'SIMULATION FOOTER',
      },
    });
    return response.json();
  }

  async createInject(scenarioId: string, input: InjectInput): Promise<InjectOutput> {
    const uri = `${this.scenarioUri}/${scenarioId}/injects`;
    const response = await this.request.post(uri, { data: input });
    if (!response.ok()) {
      throw new Error(`Failed to create inject (POST ${uri}): ${response.status()} ${response.statusText()} - ${await response.text()}`);
    }
    return response.json();
  }

  /** Launches the scenario: its injects are copied into a new running simulation, and so are its grants. */
  async launch(scenarioId: string): Promise<ScenarioLaunchOutput> {
    const uri = `${this.scenarioUri}/${scenarioId}/exercise/running`;
    const response = await this.request.post(uri);
    if (!response.ok()) {
      throw new Error(`Failed to launch scenario (POST ${uri}): ${response.status()} ${response.statusText()} - ${await response.text()}`);
    }
    return response.json();
  }

  async deleteScenario(id: string) {
    return this.request.delete(`${this.scenarioUri}/${id}`);
  }
}

export default ScenarioApiHelpers;
