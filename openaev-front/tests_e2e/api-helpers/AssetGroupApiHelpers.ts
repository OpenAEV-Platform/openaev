import { type APIRequestContext } from '@playwright/test';

import { type AssetGroupInput, type AssetGroupOutput, type UpdateAssetsOnAssetGroupInput } from '../../src/utils/api-types';
import { tenantApiPath } from '../utils/url';

class AssetGroupApiHelpers {
  readonly assetGroupUri = tenantApiPath('/api/asset_groups');

  constructor(private request: APIRequestContext) {}

  /**
   * Creates a static asset group holding the given assets. `onCreated` gets its id as soon as it exists, before the
   * assets are set: a caller tracking what to delete keeps it even when that update fails.
   */
  async createAssetGroup(name: string, assetIds: string[], onCreated: (id: string) => void = () => {}): Promise<AssetGroupOutput> {
    const input: AssetGroupInput = { asset_group_name: name };
    const response = await this.request.post(this.assetGroupUri, { data: input });
    if (!response.ok()) {
      throw new Error(`Failed to create asset group (POST ${this.assetGroupUri}): ${response.status()} ${response.statusText()} - ${await response.text()}`);
    }
    const assetGroup: AssetGroupOutput = await response.json();
    onCreated(assetGroup.asset_group_id);
    const uri = `${this.assetGroupUri}/${assetGroup.asset_group_id}/assets`;
    const assets: UpdateAssetsOnAssetGroupInput = { asset_group_assets: assetIds };
    const update = await this.request.put(uri, { data: assets });
    if (!update.ok()) {
      throw new Error(`Failed to set the assets of the asset group (PUT ${uri}): ${update.status()} ${update.statusText()} - ${await update.text()}`);
    }
    return assetGroup;
  }

  async deleteAssetGroup(id: string) {
    return this.request.delete(`${this.assetGroupUri}/${id}`);
  }
}

export default AssetGroupApiHelpers;
