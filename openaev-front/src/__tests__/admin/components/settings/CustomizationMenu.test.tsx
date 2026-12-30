import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import CustomizationMenu from '../../../../admin/components/settings/CustomizationMenu';
import { type RightMenuEntry } from '../../../../components/common/menu/RightMenu';
import { type AppAbility, defineAbility } from '../../../../utils/permissions/ability';

const { ability } = vi.hoisted(() => ({ ability: { current: undefined as AppAbility | undefined } }));

vi.mock('@filigran/design-system', () => ({ Icon: () => null }));
vi.mock('../../../../components/common/menu/RightMenu', () => ({
  default: ({ entries }: { entries: RightMenuEntry[] }) => (
    <nav>{entries.map(({ label, path }) => <a key={path} href={path}>{label}</a>)}</nav>
  ),
}));
vi.mock('../../../../utils/hooks/useAuth', () => ({ default: () => ({ settings: {} }) }));
vi.mock('../../../../utils/hooks/useEnterpriseEdition', () => ({ default: () => ({ isValidated: false }) }));
vi.mock('../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ability.current }));
vi.mock('../../../../utils/utils', () => ({ useIsFeatureEnabled: () => false }));
vi.mock('../../../../admin/components/common/entreprise_edition/EEChip', () => ({ default: () => null }));

describe('CustomizationMenu', () => {
  afterEach(cleanup);

  it.each([
    {
      capabilities: [],
      visible: false,
    },
    {
      capabilities: ['ACCESS_TENANT_SETTINGS'],
      visible: true,
    },
  ])('exposes Custom domains only with read access ($visible)', ({ capabilities, visible }) => {
    ability.current = defineAbility(capabilities, {}, false);

    render(<CustomizationMenu />);

    expect(screen.queryByRole('link', { name: 'Custom domains' }) !== null).toBe(visible);
  });
});
