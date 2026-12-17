import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { type ComponentType, type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import TagPopover from '../../../../../admin/components/settings/tags/TagPopover';

const { mockUpdateTag, submission, TAG } = vi.hoisted(() => ({
  mockUpdateTag: vi.fn(),
  submission: { result: undefined as unknown },
  TAG: {
    tag_id: 'tag-1',
    tag_name: 'test-tag',
    tag_color: '#4caf50',
  },
}));

vi.mock('../../../../../actions/tags/tag-action', () => ({
  updateTag: mockUpdateTag,
  deleteTag: vi.fn(),
}));

vi.mock('../../../../../components/i18n', () => ({ default: (Wrapped: ComponentType<{ t: (value: string) => string }>) => (props: object) => <Wrapped {...props} t={(value: string) => value} /> }));

vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ withAbility: (Wrapped: ComponentType<{ ability: { can: () => boolean } }>) => (props: object) => <Wrapped {...props} ability={{ can: () => true }} /> }));

vi.mock('../../../../../components/common/Drawer', () => ({
  default: ({ open, children }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div data-testid="drawer">{children}</div> : null),
}));

// The form is replaced by a button that submits fixed values and keeps what onSubmit returns to the form.
vi.mock('../../../../../admin/components/settings/tags/TagForm', () => ({
  default: ({ onSubmit }: { onSubmit: (data: object) => unknown }) => (
    <button
      type="button"
      aria-label="submit"
      onClick={() => {
        submission.result = onSubmit({ tag_name: TAG.tag_name });
      }}
    />
  ),
}));

const renderAndSubmit = (onUpdate: () => void) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <TagPopover tag={TAG} onUpdate={onUpdate} />
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));
  fireEvent.click(screen.getByRole('button', { name: 'submit' }));
  return submission.result;
};

describe('TagPopover', () => {
  beforeEach(() => {
    submission.result = undefined;
    mockUpdateTag.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('when the update fails', () => {
    it('given_rejected_update_should_return_errors_to_form_without_calling_onUpdate', async () => {
      // Arrange
      const formErrors = { [FORM_ERROR]: 'Request failed with status code 409' };
      mockUpdateTag.mockReturnValue(() => Promise.resolve(formErrors));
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
    it('given_updated_tag_should_call_onUpdate_and_close_drawer', async () => {
      // Arrange
      mockUpdateTag.mockReturnValue(() => Promise.resolve({
        entities: { tags: { 'tag-1': TAG } },
        result: 'tag-1',
      }));
      const onUpdate = vi.fn();

      // Act
      renderAndSubmit(onUpdate);

      // Assert
      await waitFor(() => expect(onUpdate).toHaveBeenCalledWith(TAG));
      expect(screen.queryByTestId('drawer')).toBeNull();
    });
  });
});
