import { describe, expect, it } from 'vitest';

import { hasTechnicalAction } from '../../../../../admin/components/atomic_testings/atomic_testing/atomicTestingTabUtils';
import { type InjectResultOverviewOutput } from '../../../../../utils/api-types';

const anInject = (overrides: Partial<InjectResultOverviewOutput>) => ({
  inject_id: 'inject-1',
  ...overrides,
}) as InjectResultOverviewOutput;

describe('hasTechnicalAction', () => {
  it('given a payload should be true', () => {
    // Arrange
    const inject = anInject({ inject_injector_contract: { injector_contract_payload: { payload_id: 'payload-1' } } as InjectResultOverviewOutput['inject_injector_contract'] });

    // Act & Assert
    expect(hasTechnicalAction(inject)).toBe(true);
  });

  it('given a scan injector should be true', () => {
    // Act & Assert
    expect(hasTechnicalAction(anInject({ inject_type: 'openaev_nmap' }))).toBe(true);
  });

  it('given an email should be false', () => {
    // Act & Assert
    expect(hasTechnicalAction(anInject({ inject_type: 'openaev_email' }))).toBe(false);
  });
});
