import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { IntlProvider } from 'react-intl';
import type * as ReactRedux from 'react-redux';
import { afterEach, describe, expect, it, vi } from 'vitest';

import Reset from '../../../../public/components/login/Reset';
import en from '../../../../utils/lang/en.json';

const dispatch = vi.fn();
vi.mock('react-redux', async importOriginal => ({
  ...(await importOriginal<typeof ReactRedux>()),
  useDispatch: () => dispatch,
}));
vi.mock('../../../../actions/Application', () => ({
  askReset: vi.fn(),
  validateResetToken: vi.fn(),
  resetPassword: vi.fn(),
}));

const submitCode = async () => {
  render(
    <ThemeProvider theme={createTheme()}>
      <TooltipProvider>
        <IntlProvider locale="en" defaultLocale="en" messages={en} onError={() => {}}>
          <Reset onCancel={vi.fn()} />
        </IntlProvider>
      </TooltipProvider>
    </ThemeProvider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'I already have a code' }));
  fireEvent.change(await screen.findByLabelText('Enter code'), { target: { value: 'the-code' } });
  fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
};

describe('Reset', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('given a code the API refuses should stay on the code step with a message', async () => {
    // Arrange
    dispatch.mockResolvedValue({ data: false });

    // Act
    await submitCode();

    // Assert
    await waitFor(() => expect(screen.getByLabelText('Enter code')).toHaveAccessibleDescription('The code is invalid or has expired.'));
    expect(screen.queryByLabelText('Password')).toBeNull();
  });

  it('given a code the API accepts should go to the password step', async () => {
    // Arrange
    dispatch.mockResolvedValue({ data: true });

    // Act
    await submitCode();

    // Assert
    expect(await screen.findByLabelText('Password')).toBeInTheDocument();
  });
});
