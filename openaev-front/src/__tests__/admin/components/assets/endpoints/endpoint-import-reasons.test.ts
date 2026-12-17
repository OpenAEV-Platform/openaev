import { describe, expect, it } from 'vitest';

import endpointImportReasons from '../../../../../admin/components/assets/endpoints/endpoint-import-reasons';
import { type ImportRowReason } from '../../../../../components/common/import/import-report-types';
import { type Translate } from '../../../../../components/i18n';
import en from '../../../../../utils/lang/en.json';

// Fills the placeholders like the formatter does, and refuses a key the language files lack.
const t = ((message: string, values?: Record<string, string>): string => {
  if (!(message in en)) throw new Error(`Missing translation key: ${message}`);
  return message.replace(/\{(\w+)\}/g, (_, name: string) => values?.[name] ?? `{${name}}`);
}) as Translate;

const reasons = endpointImportReasons(t);

const messageOf = (reason: ImportRowReason, params: Record<string, string> = {}) => reasons[reason].message(params);

const amber = {
  marking_type: 'TLP',
  marking_definition: 'TLP:AMBER',
};

describe('endpointImportReasons', () => {
  it('names the marking before the sentence of a conflict', () => {
    // Act
    const message = messageOf('CONFLICT', {
      ...amber,
      order: '2',
      known_order: '3',
    });

    // Assert
    expect(message).toBe('TLP:AMBER — The order differs: this row has 2, the existing marking has 3.');
  });

  it.each<[Record<string, string>, string]>([
    [{ missing_capability: 'MANAGE_MARKING_ASSIGNMENT' }, 'Placing markings on an endpoint needs the capability to assign markings.'],
    [{ missing_capability: 'MANAGE_MARKING_DEFINITION' }, 'This marking does not exist here, and creating it needs the capability to manage marking definitions.'],
    [{ cannot_assign: 'true' }, 'You would no longer see this endpoint: none of your groups would hold this marking.'],
    [{
      order: '70',
      highest_order: '60',
    }, 'Its order (70) is above the highest order you hold for its type (60).'],
  ])('explains an insufficient access from %o', (params, sentence) => {
    // Act & Assert
    expect(messageOf('INSUFFICIENT_ACCESS', {
      ...amber,
      ...params,
    })).toBe(`TLP:AMBER — ${sentence}`);
  });

  it.each<[Record<string, string>, string]>([
    [{ column: 'asset_marking_definitions' }, 'The markings must be a JSON list, as the endpoint export writes them.'],
    [{ column: 'asset_subcategory' }, 'The subcategory does not belong to the category.'],
    [{ column: 'asset_hostname' }, 'The hostname must be a valid host name: letters, digits, hyphens and dots, without spaces.'],
    [{ column: 'asset_ips' }, 'The IP addresses must be a JSON list of valid IPv4 or IPv6 addresses.'],
    [{ column: 'asset_tags' }, 'The tags must be a JSON list of tags, each with a name, as the endpoint export writes them.'],
    [{ column: 'asset_mac_addresses' }, 'The MAC addresses must be a JSON list, as the endpoint export writes them.'],
    [{}, 'This row could not be read: check its platform, architecture and category.'],
  ])('explains an invalid endpoint value from %o', (params, sentence) => {
    // Act & Assert
    expect(messageOf('INVALID_VALUE', params)).toBe(sentence);
  });

  it('explains a missing endpoint name', () => {
    // Act & Assert
    expect(messageOf('MISSING_FIELD', { column: 'asset_name' })).toBe('The name of the endpoint is required.');
  });
});
