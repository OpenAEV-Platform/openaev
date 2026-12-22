import { type APIRequestContext } from '@playwright/test';

import { type RoleInput, type RoleOutput } from '../../src/utils/api-types';
import { tenantApiPath } from '../utils/url';

export type Capability = NonNullable<RoleInput['role_capabilities']>[number];

class RoleApiHelpers {
  readonly roleUri = tenantApiPath('/api/roles');

  constructor(private request: APIRequestContext) {}

  async createRole(name: string, capabilities: Capability[]): Promise<RoleOutput> {
    const input: RoleInput = {
      role_name: name,
      role_capabilities: capabilities,
    };
    const response = await this.request.post(this.roleUri, { data: input });
    if (!response.ok()) {
      throw new Error(`Failed to create role (POST ${this.roleUri}): ${response.status()} ${response.statusText()} - ${await response.text()}`);
    }
    return response.json();
  }

  async deleteRole(id: string) {
    return this.request.delete(`${this.roleUri}/${id}`);
  }
}

export default RoleApiHelpers;
