import { type APIRequestContext } from '@playwright/test';

import {
  type CustomDashboard,
  type CustomDashboardInput,
  type EsCountInterval,
  type EsEntities,
  type EsSeries,
  type Widget,
  type WidgetInput,
} from '../../src/utils/api-types';
import { tenantApiPath } from '../utils/url';

/**
 * Builds custom dashboards, and reads their widgets as the user of the request context: what that user's
 * dashboard shows, through the same endpoints as the page. With `simulationId`, reads them as the Statistics tab of
 * that simulation does.
 */
class CustomDashboardApiHelpers {
  readonly customDashboardUri = tenantApiPath('/api/custom-dashboards');
  readonly dashboardUri: string;

  constructor(private request: APIRequestContext, simulationId?: string) {
    this.dashboardUri = tenantApiPath(simulationId ? `/api/exercises/${simulationId}/dashboard` : '/api/dashboards');
  }

  async createDashboard(name: string): Promise<CustomDashboard> {
    const input: CustomDashboardInput = { custom_dashboard_name: name };
    const response = await this.request.post(this.customDashboardUri, { data: input });
    if (!response.ok()) {
      throw new Error(`Failed to create dashboard (POST ${this.customDashboardUri}): ${response.status()} ${response.statusText()} - ${await response.text()}`);
    }
    return response.json();
  }

  async addWidget(dashboardId: string, input: WidgetInput): Promise<Widget> {
    const uri = `${this.customDashboardUri}/${dashboardId}/widgets`;
    const response = await this.request.post(uri, { data: input });
    if (!response.ok()) {
      throw new Error(`Failed to add widget (POST ${uri}): ${response.status()} ${response.statusText()} - ${await response.text()}`);
    }
    return response.json();
  }

  async deleteDashboard(id: string) {
    return this.request.delete(`${this.customDashboardUri}/${id}`);
  }

  /** The value of a number widget. */
  async count(widgetId: string): Promise<number> {
    const result: EsCountInterval = await this.read('count', widgetId, {});
    return result.interval_count;
  }

  /** The bars of a breakdown widget, keyed by the grouped value (an asset id for an asset field). */
  async series(widgetId: string): Promise<EsSeries[]> {
    return this.read('series', widgetId, {});
  }

  /** The documents of a list widget. */
  async entities(widgetId: string): Promise<EsEntities> {
    return this.read('entities', widgetId, { parameters: {} });
  }

  private async read<T>(kind: 'count' | 'series' | 'entities', widgetId: string, data: object): Promise<T> {
    const uri = `${this.dashboardUri}/${kind}/${widgetId}`;
    const response = await this.request.post(uri, { data });
    if (!response.ok()) {
      throw new Error(`Failed to read widget (POST ${uri}): ${response.status()} ${response.statusText()} - ${await response.text()}`);
    }
    return response.json();
  }
}

export default CustomDashboardApiHelpers;
