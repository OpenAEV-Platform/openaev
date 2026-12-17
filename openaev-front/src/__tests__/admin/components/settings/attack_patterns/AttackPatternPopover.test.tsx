import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import AttackPatternPopover from '../../../../../admin/components/settings/attack_patterns/AttackPatternPopover';

const { mockUpdateAttackPattern, submission, ATTACK_PATTERN } = vi.hoisted(() => ({
  mockUpdateAttackPattern: vi.fn(),
  submission: { result: undefined as unknown },
  ATTACK_PATTERN: {
    attack_pattern_id: 'attack-pattern-1',
    attack_pattern_external_id: 'T0000',
    attack_pattern_name: 'test-attack-pattern',
    attack_pattern_kill_chain_phases: [],
  },
}));

vi.mock('../../../../../actions/AttackPattern', () => ({
  updateAttackPattern: mockUpdateAttackPattern,
  deleteAttackPattern: vi.fn(),
}));

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ Can: ({ children }: { children: ReactNode }) => children }));

vi.mock('../../../../../components/common/Drawer', () => ({
  default: ({ open, children }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div data-testid="drawer">{children}</div> : null),
}));

// The form is replaced by a button that submits fixed values and keeps what onSubmit returns to the form.
vi.mock('../../../../../admin/components/settings/attack_patterns/AttackPatternForm', () => ({
  default: ({ onSubmit }: { onSubmit: (data: object) => unknown }) => (
    <button
      type="button"
      aria-label="submit"
      onClick={() => {
        submission.result = onSubmit({
          attack_pattern_name: ATTACK_PATTERN.attack_pattern_name,
          attack_pattern_kill_chain_phases: [],
        });
      }}
    />
  ),
}));

const renderAndSubmit = (onUpdate: () => void) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <AttackPatternPopover attackPattern={ATTACK_PATTERN} killChainPhasesMap={{}} onUpdate={onUpdate} onDelete={vi.fn()} />
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));
  fireEvent.click(screen.getByRole('button', { name: 'submit' }));
  return submission.result;
};

describe('AttackPatternPopover', () => {
  beforeEach(() => {
    submission.result = undefined;
    mockUpdateAttackPattern.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('when the update fails', () => {
    it('given_rejected_update_should_return_errors_to_form_without_calling_onUpdate', async () => {
      // Arrange
      const formErrors = { [FORM_ERROR]: 'Request failed with status code 409' };
      mockUpdateAttackPattern.mockReturnValue(() => Promise.resolve(formErrors));
      const onUpdate = vi.fn();

      // Act
      const result = renderAndSubmit(onUpdate);

      // Assert
      await expect(result).resolves.toEqual(formErrors);
      expect(onUpdate).not.toHaveBeenCalled();
      expect(screen.getByTestId('drawer')).toBeTruthy();
    });
  });

  describe('when the update succeeds', () => {
    it('given_updated_attack_pattern_should_call_onUpdate_and_close_drawer', async () => {
      // Arrange
      mockUpdateAttackPattern.mockReturnValue(() => Promise.resolve({
        entities: { attackpatterns: { 'attack-pattern-1': ATTACK_PATTERN } },
        result: 'attack-pattern-1',
      }));
      const onUpdate = vi.fn();

      // Act
      renderAndSubmit(onUpdate);

      // Assert
      await waitFor(() => expect(onUpdate).toHaveBeenCalledWith(ATTACK_PATTERN));
      expect(screen.queryByTestId('drawer')).toBeNull();
    });
  });
});
