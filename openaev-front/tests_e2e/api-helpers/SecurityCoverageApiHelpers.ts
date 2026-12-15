import { randomUUID } from 'node:crypto';
import * as fs from 'node:fs';

import type { APIRequestContext } from '@playwright/test';

import { tenantApiPath } from '../utils/url';

// The bundle OpenCTI sends for a security coverage, shared with the backend tests.
const COVERAGE_BUNDLE = '../openaev-api/src/test/resources/stix-bundles/security-coverage.json';

class SecurityCoverageApiHelpers {
  readonly settingsUri = tenantApiPath('/api/tenant-settings/security-coverage');
  readonly stixUri = tenantApiPath('/api/stix/process-bundle');

  constructor(private request: APIRequestContext) {}

  async setSocApproval(required: boolean) {
    const response = await this.request.put(this.settingsUri, { data: { security_coverage_require_soc_approval: required } });
    if (!response.ok()) {
      throw new Error(`Failed to set the SOC approval rule: ${response.status()} ${await response.text()}`);
    }
  }

  /**
   * Imports a security coverage as OpenCTI does and returns the id of its scenario. A coverage keeps its
   * STIX id across imports: pass the one of an earlier import to send an update of it.
   */
  async importCoverage({ coverageId = `security-coverage--${randomUUID()}`, name, manual = false }: {
    coverageId?: string;
    name: string;
    manual?: boolean;
  }): Promise<{
    coverageId: string;
    scenarioId: string;
  }> {
    const event = JSON.parse(fs.readFileSync(COVERAGE_BUNDLE, 'utf-8'));
    const coverage = event.event.stix_objects.objects[0];
    coverage.id = coverageId;
    coverage.name = name;
    coverage.auto_enrichment_disable = manual;
    // OpenAEV refuses an update that is not newer than the coverage it holds.
    coverage.modified = new Date().toISOString();
    event.internal.work_id = `work_e2e_${randomUUID()}`;
    event.event.stix_objects = JSON.stringify(event.event.stix_objects);
    const response = await this.request.post(this.stixUri, { data: event });
    // A bundle refused by the processing rules is answered 200 with no body, as OpenCTI expects.
    if (!response.ok() || !(await response.text())) {
      throw new Error(`Failed to import the coverage: ${response.status()} ${await response.text()}`);
    }
    const { scenarioId } = await response.json();
    return {
      coverageId,
      scenarioId,
    };
  }
}

export default SecurityCoverageApiHelpers;
