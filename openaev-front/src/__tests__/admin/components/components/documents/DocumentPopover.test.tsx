import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type ReactNode } from 'react';
import { Provider } from 'react-redux';
import { applyMiddleware, createStore } from 'redux';
import { thunk } from 'redux-thunk';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import DocumentPopover from '../../../../../admin/components/components/documents/DocumentPopover';

const { mockUpdateDocument, submission, DOCUMENT } = vi.hoisted(() => ({
  mockUpdateDocument: vi.fn(),
  submission: { result: undefined as unknown },
  DOCUMENT: {
    document_id: 'document-1',
    document_name: 'test-document.txt',
    document_description: 'test-description',
    document_tags: [],
    document_exercises: [],
    document_scenarios: [],
  },
}));

vi.mock('../../../../../actions/Document', () => ({
  updateDocument: mockUpdateDocument,
  deleteDocument: vi.fn(),
}));

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));

vi.mock('../../../../../components/common/Drawer', () => ({
  default: ({ open, children }: {
    open: boolean;
    children: ReactNode;
  }) => (open ? <div data-testid="drawer">{children}</div> : null),
}));

// The form is replaced by a button that submits fixed values and keeps the promise returned by onSubmit.
vi.mock('../../../../../admin/components/components/documents/DocumentForm', () => ({
  default: ({ onSubmit }: { onSubmit: (data: object) => unknown }) => (
    <button
      type="button"
      aria-label="submit"
      onClick={() => {
        submission.result = onSubmit({
          document_description: DOCUMENT.document_description,
          document_tags: [],
          document_exercises: [],
          document_scenarios: [],
        });
      }}
    />
  ),
}));

const renderAndSubmit = (onUpdate: () => void) => {
  const store = createStore((state: object = {}) => state, applyMiddleware(thunk));
  render(
    <Provider store={store}>
      <DocumentPopover document={DOCUMENT} onUpdate={onUpdate} />
    </Provider>,
  );
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  fireEvent.click(screen.getByRole('menuitem', { name: 'Update' }));
  fireEvent.click(screen.getByRole('button', { name: 'submit' }));
  return submission.result;
};

describe('DocumentPopover', () => {
  beforeEach(() => {
    submission.result = undefined;
    mockUpdateDocument.mockReset();
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  describe('when the update fails', () => {
    it('given_rejected_update_should_not_throw_nor_call_onUpdate_and_keep_drawer_open', async () => {
      // Arrange
      mockUpdateDocument.mockReturnValue(() => Promise.resolve({ document_description: 'Request failed with status code 404' }));
      const onUpdate = vi.fn();

      // Act
      const result = renderAndSubmit(onUpdate);

      // Assert
      await expect(result).resolves.toBeUndefined();
      expect(onUpdate).not.toHaveBeenCalled();
      expect(screen.getByTestId('drawer')).toBeTruthy();
    });
  });

  describe('when the update succeeds', () => {
    it('given_updated_document_should_call_onUpdate_and_close_drawer', async () => {
      // Arrange
      mockUpdateDocument.mockReturnValue(() => Promise.resolve({
        entities: { documents: { 'document-1': DOCUMENT } },
        result: 'document-1',
      }));
      const onUpdate = vi.fn();

      // Act
      renderAndSubmit(onUpdate);

      // Assert
      await waitFor(() => expect(onUpdate).toHaveBeenCalledWith(DOCUMENT));
      expect(screen.queryByTestId('drawer')).toBeNull();
    });
  });
});
