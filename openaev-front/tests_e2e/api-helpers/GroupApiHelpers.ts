import { type APIRequestContext } from '@playwright/test';

import {
  type GroupGrantInput,
  type GroupUpdateMarkingsInput,
  type GroupUpdateRolesInput,
  type GroupUpdateUsersInput,
  type TenantGroupCreateInput,
  type TenantGroupGrantOutput,
  type TenantGroupOutput,
} from '../../src/utils/api-types';
import { tenantApiPath } from '../utils/url';

interface GroupApiOutput {
  group_id: string;
  group_name: string;
  group_users: string[];
}

class GroupApiHelpers {
  readonly groupUri = tenantApiPath('/api/groups');

  constructor(private request: APIRequestContext) {}

  async findGroupByName(name: string): Promise<GroupApiOutput> {
    const response = await this.request.post(`${this.groupUri}/search`, {
      data: {
        textSearch: name,
        page: 0,
        size: 20,
      },
    });
    if (!response.ok()) {
      throw new Error(`Failed to search group ${name}: ${response.status()} - ${await response.text()}`);
    }
    const { content } = (await response.json()) as { content: GroupApiOutput[] };
    const group = content.find(g => g.group_name === name);
    if (!group) {
      throw new Error(`Group ${name} not found in the default tenant`);
    }
    return group;
  }

  /** The endpoint replaces the whole member list, so the current members are kept. */
  async addUserToGroup(groupName: string, userId: string): Promise<void> {
    const group = await this.findGroupByName(groupName);
    if (group.group_users.includes(userId)) {
      return;
    }
    const response = await this.request.put(`${this.groupUri}/${group.group_id}/users`, { data: { group_users: [...group.group_users, userId] } });
    if (!response.ok()) {
      throw new Error(`Failed to add user to group ${groupName}: ${response.status()} - ${await response.text()}`);
    }
  }

  /** Returns the created grant, to delete it once the test is done. */
  async addGrant(groupName: string, input: GroupGrantInput): Promise<TenantGroupGrantOutput> {
    const group = await this.findGroupByName(groupName);
    return this.addGrantToGroup(group.group_id, input);
  }

  /** The grant the group holds on `resourceId`, including one copied at launch from a scenario to its simulation. */
  async findGrant(groupId: string, resourceId: string): Promise<TenantGroupGrantOutput> {
    const uri = `${this.groupUri}/${groupId}`;
    const response = await this.request.get(uri);
    if (!response.ok()) {
      throw new Error(`Failed to get group ${groupId} (GET ${uri}): ${response.status()} - ${await response.text()}`);
    }
    const { group_grants: grants = [] } = (await response.json()) as TenantGroupOutput;
    const grant = grants.find(g => g.grant_resource === resourceId);
    if (!grant) {
      throw new Error(`No grant on ${resourceId} in group ${groupId}`);
    }
    return grant;
  }

  async deleteGrant(grant: TenantGroupGrantOutput): Promise<void> {
    await this.request.delete(`${this.groupUri}/${grant.grant_group}/grants/${grant.grant_id}`);
  }

  /**
   * A group of its own, with its roles, its marking clearance and its only member. `onCreated` gets its id as soon as
   * it exists, before those updates: a caller tracking what to delete keeps it even when one of them fails.
   */
  async createGroup(
    name: string,
    roleIds: string[],
    markingIds: string[],
    userIds: string[],
    onCreated: (id: string) => void = () => {},
  ): Promise<TenantGroupOutput> {
    const input: TenantGroupCreateInput = { group_name: name };
    const response = await this.request.post(this.groupUri, { data: input });
    if (!response.ok()) {
      throw new Error(`Failed to create group ${name} (POST ${this.groupUri}): ${response.status()} - ${await response.text()}`);
    }
    const group: TenantGroupOutput = await response.json();
    onCreated(group.group_id);
    const roles: GroupUpdateRolesInput = { group_roles: roleIds };
    const markings: GroupUpdateMarkingsInput = { group_markings: markingIds };
    const users: GroupUpdateUsersInput = { group_users: userIds };
    for (const [path, data] of [['roles', roles], ['markings', markings], ['users', users]] as const) {
      const uri = `${this.groupUri}/${group.group_id}/${path}`;
      // eslint-disable-next-line no-await-in-loop -- each update reads the group the previous one wrote
      const update = await this.request.put(uri, { data });
      if (!update.ok()) {
        // eslint-disable-next-line no-await-in-loop
        throw new Error(`Failed to set the ${path} of group ${name} (PUT ${uri}): ${update.status()} - ${await update.text()}`);
      }
    }
    return group;
  }

  /** Returns the created grant, to delete it once the test is done. */
  async addGrantToGroup(groupId: string, input: GroupGrantInput): Promise<TenantGroupGrantOutput> {
    const uri = `${this.groupUri}/${groupId}/grants`;
    const response = await this.request.post(uri, { data: input });
    if (!response.ok()) {
      throw new Error(`Failed to add grant to group ${groupId} (POST ${uri}): ${response.status()} - ${await response.text()}`);
    }
    const { group_grants: grants = [] } = (await response.json()) as TenantGroupOutput;
    const grant = grants.find(g => g.grant_resource === input.grant_resource && g.grant_name === input.grant_name);
    if (!grant) {
      throw new Error(`Grant ${input.grant_name} on ${input.grant_resource} missing from group ${groupId}`);
    }
    return grant;
  }

  async deleteGroup(id: string) {
    return this.request.delete(`${this.groupUri}/${id}`);
  }
}

export default GroupApiHelpers;
