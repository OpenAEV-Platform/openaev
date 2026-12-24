import { describe, expect, it } from 'vitest';

import {
  groupAssetOwnerRows,
  isOwnerCandidate,
  ownerLink,
  relationSourceLabel,
  toAssetOwnerRows,
} from '../../../../../admin/components/assets/asset/asset-owners';

describe('asset owners', () => {
  const owners = [
    {
      asset_owner_id: 'o1',
      asset_owner_role: 'MANAGED_BY' as const,
      asset_owner_kind: 'TEAM' as const,
      asset_owner_target_id: 't1',
      asset_owner_name: 'Infra',
    },
    {
      asset_owner_id: 'o2',
      asset_owner_role: 'OWNED_BY' as const,
      asset_owner_kind: 'USER' as const,
      asset_owner_target_id: 'u1',
      asset_owner_name: 'Alice',
    },
    { asset_owner_id: 'o3' },
  ];

  it('maps persons and teams, drops incomplete rows and sorts by name', () => {
    const rows = toAssetOwnerRows(owners);
    expect(rows.map(row => row.id)).toEqual(['o2', 'o1']);
    expect(rows[0]).toMatchObject({
      kind: 'person',
      targetId: 'u1',
    });
    expect(rows[1]).toMatchObject({
      kind: 'team',
      targetId: 't1',
    });
  });

  it('groups business owners before technical owners', () => {
    const groups = groupAssetOwnerRows(toAssetOwnerRows(owners));
    expect(groups.map(group => group.role)).toEqual(['OWNED_BY', 'MANAGED_BY']);
  });

  it('does not offer a person or team already holding the role', () => {
    const rows = toAssetOwnerRows(owners);
    expect(isOwnerCandidate(rows, 'OWNED_BY', 'person', 'u1')).toBe(false);
    expect(isOwnerCandidate(rows, 'MANAGED_BY', 'person', 'u1')).toBe(true);
    expect(isOwnerCandidate(rows, 'MANAGED_BY', 'team', 't1')).toBe(false);
  });

  it.each([
    ['MANUAL', null],
    [undefined, null],
    ['AGENT', 'Agent'],
    ['COLLECTOR', 'Collector'],
    ['SYNC', 'Sync'],
  ])('labels the link source %s as %s', (source, label) => {
    expect(relationSourceLabel(source)).toBe(label);
  });

  it('links to the person or team page', () => {
    const rows = toAssetOwnerRows(owners);
    expect(ownerLink(rows[0])).toBe('/admin/persons/u1');
    expect(ownerLink(rows[1])).toBe('/admin/teams/t1');
  });
});
