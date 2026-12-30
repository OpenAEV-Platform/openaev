import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';

import installChatbotCsrf from '../../../../admin/components/ariane/installChatbotCsrf';

const TENANT_ID = '11111111-1111-4111-8111-111111111111';

vi.mock('../../../../network', () => ({ getCsrfToken: () => 'csrf-token' }));
vi.mock('../../../../utils/url-helper', () => ({ getCurrentTenantId: () => TENANT_ID }));

const fetchMock = vi.fn<typeof fetch>(async () => new Response());

const sentHeaders = () => new Headers(fetchMock.mock.calls[0][1]?.headers);

describe('installChatbotCsrf', () => {
  beforeAll(() => {
    window.fetch = fetchMock;
    installChatbotCsrf();
  });

  beforeEach(() => {
    fetchMock.mockClear();
  });

  it('given_aStop_should_nameTheCurrentTenantAndKeepThePanelHeaders', async () => {
    // Act
    await window.fetch('/api/xtmone/chat/messages/cancel', {
      method: 'POST',
      headers: { 'X-Chat-Client-Id': 'panel-1' },
    });

    // Assert
    expect(sentHeaders().get('X-Tenant-Ids')).toBe(TENANT_ID);
    expect(sentHeaders().get('X-XSRF-TOKEN')).toBe('csrf-token');
    expect(sentHeaders().get('X-Chat-Client-Id')).toBe('panel-1');
  });

  it('given_anotherChatCall_should_nameNoTenant', async () => {
    // Act
    await window.fetch('/api/xtmone/chat/messages', { method: 'POST' });

    // Assert
    expect(sentHeaders().get('X-Tenant-Ids')).toBeNull();
    expect(sentHeaders().get('X-XSRF-TOKEN')).toBe('csrf-token');
  });

  it('given_aCallOutsideTheChat_should_leaveItUntouched', async () => {
    // Act
    await window.fetch('/api/tags');

    // Assert
    expect([...sentHeaders()]).toEqual([]);
  });
});
