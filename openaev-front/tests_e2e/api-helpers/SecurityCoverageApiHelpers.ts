import type { APIRequestContext } from '@playwright/test';

import { tenantApiPath } from '../utils/url';

class SecurityCoverageApiHelpers {
  readonly settingsUri = tenantApiPath('/api/tenant-settings/security-coverage');

  constructor(private request: APIRequestContext) {}

  async setSocApproval(required: boolean) {
    const response = await this.request.put(this.settingsUri, { data: { security_coverage_require_soc_approval: required } });
    if (!response.ok()) {
      throw new Error(`Failed to set the SOC approval rule: ${response.status()} ${await response.text()}`);
    }
  }
}

export default SecurityCoverageApiHelpers;
