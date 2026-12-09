import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { type ReactNode } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { afterEach, describe, expect, it, vi } from 'vitest';

import CapabilitiesTab from '../../../../../admin/components/settings/roles/CapabilitiesTab';
import { type CapabilityOutput } from '../../../../../utils/api-types';

const { TREE, formatter, grants, scopeResult } = vi.hoisted(() => ({
  formatter: { t: (value: string) => value },
  grants: { holdsCapability: (capability?: string) => capability !== 'UNHELD' },
  scopeResult: { scope: 'TENANT' },
  TREE: [
    {
      capability_value: 'HELD',
      capability_checkable: true,
      capability_children: [],
    },
    {
      capability_value: 'UNHELD',
      capability_checkable: true,
      capability_children: [],
    },
  ] as unknown as CapabilityOutput[],
}));

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => formatter }));

vi.mock('../../../../../utils/hooks/useCapabilityGrants', () => ({ default: () => grants }));

vi.mock('../../../../../admin/components/settings/roles/RoleScopeContext', () => ({ useRoleScope: () => scopeResult }));

// The box always reports its click, so the toggle rule itself is exercised.
vi.mock('@filigran/design-system', () => ({
  Checkbox: ({ checked, disabled, onCheckedChange, ...rest }: {
    'checked': boolean;
    'disabled': boolean;
    'onCheckedChange': (checked: boolean) => void;
    'aria-label': string;
  }) => (
    <button
      type="button"
      role="checkbox"
      aria-checked={checked}
      aria-disabled={disabled}
      aria-label={rest['aria-label']}
      onClick={() => onCheckedChange(!checked)}
    />
  ),
  Tooltip: ({ children }: { children: ReactNode }) => <>{children}</>,
  TooltipTrigger: ({ children }: { children: ReactNode }) => <>{children}</>,
  TooltipContent: ({ children }: { children: ReactNode }) => <span>{children}</span>,
}));

const Harness = () => {
  const methods = useForm<{ capabilities: string[] }>({ defaultValues: { capabilities: ['HELD', 'UNHELD'] } });
  return (
    <FormProvider {...methods}>
      {TREE.map(capability => (
        <CapabilitiesTab<{ capabilities: string[] }>
          key={capability.capability_value}
          capabilities={TREE}
          capability={capability}
          fieldName="capabilities"
        />
      ))}
    </FormProvider>
  );
};

describe('CapabilitiesTab', () => {
  afterEach(cleanup);

  it('leaves a selected capability the user does not hold after a click and shows the new tooltip', () => {
    // -------- Arrange --------
    render(<Harness />);
    const box = screen.getByRole('checkbox', { name: 'UNHELD' });

    // -------- Act --------
    fireEvent.click(box);

    // -------- Assert --------
    expect(box.getAttribute('aria-checked')).toBe('true');
    expect(box.getAttribute('aria-disabled')).toBe('true');
    expect(screen.getByText('The current user does not have this capability: it cannot be granted or removed')).toBeTruthy();
  });

  it('toggles a capability the user holds both ways', () => {
    // -------- Arrange --------
    render(<Harness />);
    const box = screen.getByRole('checkbox', { name: 'HELD' });

    // -------- Act & Assert --------
    fireEvent.click(box);
    expect(box.getAttribute('aria-checked')).toBe('false');
    fireEvent.click(box);
    expect(box.getAttribute('aria-checked')).toBe('true');
  });
});
