import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useFormContext } from 'react-hook-form';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import InjectorContractForm from '../../../../../../admin/components/integrations/injectors/injector_contracts/InjectorContractForm';
import { REMEDIATION_TAB } from '../../../../../../admin/components/threat_arsenal/hook/useRemediationTab';
import { EMPTY_REMEDIATION } from '../../../../../../admin/components/threat_arsenal/utils/actionFormValues';

vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));
vi.mock('../../../../../../store', () => ({ useHelper: () => [] }));
vi.mock('../../../../../../utils/utils', async importOriginal => ({
  ...await importOriginal<object>(),
  useIsFeatureEnabled: () => true,
}));
vi.mock('../../../../../../utils/hooks/useEnterpriseEdition', () => ({ default: () => ({ isValidated: true }) }));
vi.mock('../../../../../../components/fields/AttackPatternFieldController', () => ({ default: () => null }));
vi.mock('../../../../../../components/fields/TagFieldController', () => ({ default: () => null }));
vi.mock('../../../../../../components/fields/DomainFieldController', () => ({ default: () => <div data-testid="domains" /> }));

// The remediation form is replaced by a button that writes the remediation under test.
const { written } = vi.hoisted(() => ({ written: { title: '' } }));
vi.mock('../../../../../../admin/components/threat_arsenal/form/ActionRemediationFormTab', () => {
  const RemediationWriter = () => {
    const { setValue } = useFormContext();
    const write = () => setValue('action_remediation', {
      ...EMPTY_REMEDIATION,
      threat_arsenal_remediation_title: written.title,
    }, { shouldDirty: true });
    return <button type="button" aria-label="Write the remediation" onClick={write} />;
  };
  return { default: RemediationWriter };
});

const updateFromRemediationTab = async (title: string, domains: string[]) => {
  written.title = title;
  const onSubmit = vi.fn();
  render(
    <ThemeProvider theme={createTheme()}>
      <InjectorContractForm
        editing
        initialTab={REMEDIATION_TAB}
        initialValues={{ injector_contract_domains: domains }}
        remediation={{ actionId: 'action-1' }}
        onSubmit={onSubmit}
        handleClose={vi.fn()}
      />
    </ThemeProvider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'Write the remediation' }));
  const update = screen.getByRole('button', { name: 'Update' });
  await waitFor(() => expect(update.hasAttribute('disabled')).toBe(false));
  fireEvent.click(update);
  return onSubmit;
};

describe('InjectorContractForm updated from the Remediation tab', () => {
  beforeEach(() => vi.clearAllMocks());
  afterEach(cleanup);

  it('given an empty domain should open the General tab, where the error is', async () => {
    // Act
    const onSubmit = await updateFromRemediationTab('Apply the vendor patch', []);

    // Assert
    expect(await screen.findByTestId('domains')).toBeTruthy();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given an error on both tabs should open the General tab', async () => {
    // Act
    const onSubmit = await updateFromRemediationTab('', []);

    // Assert
    expect(await screen.findByTestId('domains')).toBeTruthy();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given a valid form should submit it and stay on the Remediation tab', async () => {
    // Act
    const onSubmit = await updateFromRemediationTab('Apply the vendor patch', ['domain-1']);

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledOnce());
    expect(screen.queryByTestId('domains')).toBeNull();
  });
});
