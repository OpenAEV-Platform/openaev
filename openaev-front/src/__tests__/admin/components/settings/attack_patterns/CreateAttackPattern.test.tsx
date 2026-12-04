import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { type ComponentType, type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import CreateAttackPattern from '../../../../../admin/components/settings/attack_patterns/CreateAttackPattern';

const { mockAddAttackPattern, submission, ATTACK_PATTERN_INPUT } = vi.hoisted(() => ({
  mockAddAttackPattern: vi.fn(),
  submission: { result: undefined as unknown },
  ATTACK_PATTERN_INPUT: {
    attack_pattern_external_id: 'T0000',
    attack_pattern_name: 'test-attack-pattern',
    attack_pattern_kill_chain_phases: [],
  },
}));

vi.mock('../../../../../actions/AttackPattern', () => ({ addAttackPattern: mockAddAttackPattern }));

vi.mock('../../../../../components/i18n', () => ({ default: (Wrapped: ComponentType<{ t: (value: string) => string }>) => (props: object) => <Wrapped {...props} t={(value: string) => value} /> }));

vi.mock('../../../../../components/common/ButtonCreate', () => ({ default: ({ onClick }: { onClick: () => void }) => <button type="button" aria-label="open" onClick={onClick} /> }));

vi.mock('../../../../../components/common/Drawer', () => ({
  default: ({ open, children }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div data-testid="drawer">{children}</div> : null),
}));

// The form is replaced by a button that submits fixed values and keeps what onSubmit returns to the form.
vi.mock('../../../../../admin/components/settings/attack_patterns/AttackPatternForm', () => ({
  default: ({ onSubmit }: { onSubmit: (data: typeof ATTACK_PATTERN_INPUT) => unknown }) => (
    <button
      type="button"
      aria-label="submit"
      onClick={() => {
        submission.result = onSubmit(ATTACK_PATTERN_INPUT);
      }}
    />
  ),
}));

const renderAndSubmit = (onCreate: () => void) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <CreateAttackPattern onCreate={onCreate} />
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'open' }));
  fireEvent.click(screen.getByRole('button', { name: 'submit' }));
  return submission.result;
};

describe('CreateAttackPattern', () => {
  beforeEach(() => {
    submission.result = undefined;
    mockAddAttackPattern.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('when the creation fails', () => {
    it('given_rejected_creation_should_return_errors_to_form_without_calling_onCreate', async () => {
      // Arrange
      const formErrors = { [FORM_ERROR]: 'Request failed with status code 409' };
      mockAddAttackPattern.mockReturnValue(() => Promise.resolve(formErrors));
      const onCreate = vi.fn();

      // Act
      const result = renderAndSubmit(onCreate);

      // Assert
      await expect(result).resolves.toEqual(formErrors);
      expect(onCreate).not.toHaveBeenCalled();
      expect(screen.getByTestId('drawer')).toBeTruthy();
    });
  });

  describe('when the creation succeeds', () => {
    it('given_created_attack_pattern_should_call_onCreate_and_close_drawer', async () => {
      // Arrange
      const attackPattern = {
        attack_pattern_id: 'attack-pattern-1',
        ...ATTACK_PATTERN_INPUT,
      };
      mockAddAttackPattern.mockReturnValue(() => Promise.resolve({
        entities: { attackpatterns: { 'attack-pattern-1': attackPattern } },
        result: 'attack-pattern-1',
      }));
      const onCreate = vi.fn();

      // Act
      renderAndSubmit(onCreate);

      // Assert
      await waitFor(() => expect(onCreate).toHaveBeenCalledWith(attackPattern));
      expect(screen.queryByTestId('drawer')).toBeNull();
    });
  });
});
