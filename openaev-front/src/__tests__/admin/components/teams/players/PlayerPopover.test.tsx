import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { type UserStore } from '../../../../../admin/components/teams/players/Player';
import PlayerPopover from '../../../../../admin/components/teams/players/PlayerPopover';

const { mockUpdatePlayer, submission, PLAYER } = vi.hoisted(() => ({
  mockUpdatePlayer: vi.fn(),
  submission: { result: undefined as unknown },
  PLAYER: {
    user_id: 'player-1',
    user_email: 'player@example.com',
    user_firstname: 'test-firstname',
    user_admin: false,
    user_organization: undefined,
    user_tags: [],
    user_teams: [],
  },
}));

vi.mock('../../../../../actions/users/User', () => ({
  updatePlayer: mockUpdatePlayer,
  deletePlayer: vi.fn(),
}));

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

vi.mock('../../../../../store', () => ({
  useHelper: () => ({
    organizationsMap: {},
    tagsMap: {},
    currentUser: { user_id: 'current-user' },
  }),
}));

vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));

vi.mock('../../../../../components/common/Drawer', () => ({
  default: ({ open, children }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div data-testid="drawer">{children}</div> : null),
}));

// The form is replaced by a button that submits fixed values and keeps what onSubmit returns to the form.
vi.mock('../../../../../admin/components/teams/players/PlayerForm', () => ({
  default: ({ onSubmit }: { onSubmit: (data: object) => unknown }) => (
    <button
      type="button"
      aria-label="submit"
      onClick={() => {
        submission.result = onSubmit({
          user_email: PLAYER.user_email,
          user_firstname: PLAYER.user_firstname,
          user_tags: [],
        });
      }}
    />
  ),
}));

const renderAndSubmit = (onUpdate: (user: UserStore) => void) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <PlayerPopover user={PLAYER as UserStore} openEditOnInit onUpdate={onUpdate} />
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'submit' }));
  return submission.result;
};

describe('PlayerPopover', () => {
  beforeEach(() => {
    submission.result = undefined;
    mockUpdatePlayer.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('when the update fails', () => {
    it('given_rejected_update_should_return_errors_to_form_without_calling_onUpdate', async () => {
      // Arrange
      const formErrors = { [FORM_ERROR]: 'Request failed with status code 404' };
      mockUpdatePlayer.mockReturnValue(() => Promise.resolve(formErrors));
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
    it('given_updated_player_should_call_onUpdate_and_close_drawer', async () => {
      // Arrange
      mockUpdatePlayer.mockReturnValue(() => Promise.resolve({
        entities: { users: { 'player-1': PLAYER } },
        result: 'player-1',
      }));
      const onUpdate = vi.fn();

      // Act
      renderAndSubmit(onUpdate);

      // Assert
      await waitFor(() => expect(onUpdate).toHaveBeenCalledWith(PLAYER));
      expect(screen.queryByTestId('drawer')).toBeNull();
    });
  });
});
