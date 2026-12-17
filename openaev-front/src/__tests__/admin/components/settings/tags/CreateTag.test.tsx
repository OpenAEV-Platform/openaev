import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { FORM_ERROR } from 'final-form';
import { type ComponentType, type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import CreateTag from '../../../../../admin/components/settings/tags/CreateTag';

const { mockAddTag, submission, TAG_INPUT } = vi.hoisted(() => ({
  mockAddTag: vi.fn(),
  submission: { result: undefined as unknown },
  TAG_INPUT: {
    tag_name: 'test-tag',
    tag_color: '#4caf50',
  },
}));

vi.mock('../../../../../actions/tags/tag-action', () => ({ addTag: mockAddTag }));

vi.mock('../../../../../components/i18n', () => ({ default: (Wrapped: ComponentType<{ t: (value: string) => string }>) => (props: object) => <Wrapped {...props} t={(value: string) => value} /> }));

vi.mock('../../../../../components/common/ButtonCreate', () => ({ default: ({ onClick }: { onClick: () => void }) => <button type="button" aria-label="open" onClick={onClick} /> }));

vi.mock('../../../../../components/common/Drawer', () => ({
  default: ({
    open,
    children,
  }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div data-testid="drawer">{children}</div> : null),
}));

// The form is replaced by a button that submits fixed values and keeps what onSubmit returns to the form.
vi.mock('../../../../../admin/components/settings/tags/TagForm', () => ({
  default: ({ onSubmit }: { onSubmit: (data: typeof TAG_INPUT) => unknown }) => (
    <button
      type="button"
      aria-label="submit"
      onClick={() => {
        submission.result = onSubmit(TAG_INPUT);
      }}
    />
  ),
}));

const renderAndSubmit = (onCreate: () => void) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <CreateTag onCreate={onCreate} />
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'open' }));
  fireEvent.click(screen.getByRole('button', { name: 'submit' }));
  return submission.result;
};

describe('CreateTag', () => {
  beforeEach(() => {
    submission.result = undefined;
    mockAddTag.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('when the creation fails', () => {
    it('given_rejected_creation_should_return_errors_to_form_without_calling_onCreate', async () => {
      // Arrange
      const formErrors = { [FORM_ERROR]: 'Request failed with status code 409' };
      mockAddTag.mockReturnValue(() => Promise.resolve(formErrors));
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
    it('given_created_tag_should_call_onCreate_and_close_drawer', async () => {
      // Arrange
      const tag = {
        tag_id: 'tag-1',
        ...TAG_INPUT,
      };
      mockAddTag.mockReturnValue(() => Promise.resolve({
        entities: { tags: { 'tag-1': tag } },
        result: 'tag-1',
      }));
      const onCreate = vi.fn();

      // Act
      renderAndSubmit(onCreate);

      // Assert
      await waitFor(() => expect(onCreate).toHaveBeenCalledWith(tag));
      expect(screen.queryByTestId('drawer')).toBeNull();
    });
  });
});
