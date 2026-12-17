import { describe, expect, it } from 'vitest';

import { eventTypeLabel, eventTypeSeverity, eventTypesOf, TRIGGER_RESOURCE_TYPES } from '../../../../../admin/components/profile/triggers/triggerUtils';

describe('eventTypeSeverity', () => {
  it('gives every event type of every trigger resource type an explicit severity', () => {
    const eventTypes = new Set(TRIGGER_RESOURCE_TYPES.flatMap(option => eventTypesOf(option.value)));
    eventTypes.forEach((eventType) => {
      expect({
        eventType,
        severity: eventTypeSeverity(eventType),
      }).not.toEqual({
        eventType,
        severity: 'neutral',
      });
    });
  });

  it('treats a critical asset reached like a blocked sync', () => {
    expect(eventTypeSeverity('CRITICAL_ASSET_REACHED')).toBe('critical');
    expect(eventTypeSeverity('CRITICAL_ASSET_REACHED')).toBe(eventTypeSeverity('SYNC_BLOCKED'));
  });

  it('falls back to neutral for an unknown event type', () => {
    expect(eventTypeSeverity('UNKNOWN_EVENT')).toBe('neutral');
  });
});

describe('triggerUtils', () => {
  describe('eventTypesOf', () => {
    it.each<[string, string[]]>([
      ['SCENARIO', ['CREATE', 'UPDATE', 'DELETE', 'SCORE_DEGRADATION', 'REVOKED', 'PAYLOAD_REVOKED', 'PAYLOAD_REJECTED', 'PAYLOAD_PENDING_APPROVAL', 'NEW_PAYLOAD_VERSION']],
      ['PAYLOAD', ['CREATE', 'UPDATE', 'DELETE', 'REVOKED', 'REVOCATION_LIFTED', 'APPROVAL_PENDING', 'REJECTED', 'BASE_UPDATE_AVAILABLE']],
      ['CATALOG_SYNC', ['RELEASE_RECEIVED', 'INSTALLED_AUTOMATICALLY', 'SYNC_BLOCKED']],
    ])('offers the events %s sends', (resourceType, expected) => {
      // Act
      const eventTypes = eventTypesOf(resourceType);

      // Assert
      expect(eventTypes).toEqual(expected);
    });
  });

  describe('eventTypeLabel', () => {
    it.each([
      ['CREATE', 'Create'],
      ['PAYLOAD_REVOKED', 'Payload revoked'],
      ['RELEASE_RECEIVED', 'Release received'],
    ])('labels %s as %s', (eventType, expected) => {
      // Act & Assert
      expect(eventTypeLabel(eventType)).toBe(expected);
    });
  });
});

describe('triggerUtils, payload approval events', () => {
  it('given the payload resource type should offer pending approval and rejected next to revoked', () => {
    // Act
    const events = eventTypesOf('PAYLOAD');

    // Assert
    expect(events).toEqual(expect.arrayContaining(['REVOKED', 'APPROVAL_PENDING', 'REJECTED']));
    expect(events).not.toContain('APPROVED');
    expect(events).not.toContain('SUPERSEDED');
  });

  it('given the scenario resource type should offer payload rejected and payload pending approval next to payload revoked', () => {
    // Act
    const events = eventTypesOf('SCENARIO');

    // Assert
    expect(events).toEqual(expect.arrayContaining(['PAYLOAD_REVOKED', 'PAYLOAD_REJECTED', 'PAYLOAD_PENDING_APPROVAL']));
  });
});
