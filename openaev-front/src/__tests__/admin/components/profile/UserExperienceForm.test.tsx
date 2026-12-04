import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import UserExperienceForm, { type UserExperienceFormInput } from '../../../../admin/components/profile/UserExperienceForm';

vi.mock('../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));
// The dashboard field loads the dashboards from the API: the form only needs its value.
vi.mock('../../../../components/fields/CustomDashboardAutocompleteFieldController', () => ({ default: () => null }));

const savedValues: UserExperienceFormInput = {
  user_theme: 'dark',
  user_lang: 'en',
  user_home_dashboard: '',
};

// The update button is enabled once a field changes; submitting the form runs the same validation.
const submitForm = (initialValues: UserExperienceFormInput) => {
  const onSubmit = vi.fn();
  const { container } = render(
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <UserExperienceForm onSubmit={onSubmit} initialValues={initialValues} />
      </TooltipProvider>
    </ThemeProvider>,
  );
  fireEvent.submit(container.querySelector('form') as HTMLFormElement);
  return onSubmit;
};

describe('UserExperienceForm', () => {
  afterEach(cleanup);

  it('given a theme and a language should submit them, without a home dashboard when none is set', async () => {
    // Act
    const onSubmit = submitForm(savedValues);

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());
    expect(onSubmit.mock.calls[0][0]).toEqual({
      user_theme: 'dark',
      user_lang: 'en',
      user_home_dashboard: undefined,
    });
  });

  it.each([
    ['theme', { user_theme: '' }],
    ['language', { user_lang: '' }],
  ] as const)('given no %s should show the error and not submit', async (_label, emptied) => {
    // Act
    const onSubmit = submitForm({
      ...savedValues,
      ...emptied,
    });

    // Assert
    expect(await screen.findByText('Should not be empty')).toBeDefined();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
