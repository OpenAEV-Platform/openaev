import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import DraftNameDialog from '../../../../../admin/components/threat_arsenal/drafts/DraftNameDialog';
import { type PayloadDraftOutput } from '../../../../../utils/api-types';

vi.mock('../../../../../components/i18n', () => ({
  useFormatter: () => ({
    t: (value: string, values?: Record<string, string>) => Object.entries(values ?? {})
      .reduce((text, [key, val]) => text.replace(`{${key}}`, val), value),
  }),
}));

const drafts: PayloadDraftOutput[] = [{
  draft_id: 'd1',
  draft_name: 'Draft from v1.0.0',
  draft_content: {},
  draft_created_at: '2026-12-10T10:00:00Z',
  draft_updated_at: '2026-12-10T10:00:00Z',
}];

const renderDialog = (onSubmit = vi.fn().mockResolvedValue(undefined), exceptDraftId?: string) => render(
  <DraftNameDialog
    open
    title="Name the draft"
    initialName="Draft 2 from v1.0.0"
    drafts={drafts}
    exceptDraftId={exceptDraftId}
    submitLabel="Create draft"
    onClose={vi.fn()}
    onSubmit={onSubmit}
  />,
);

const nameField = () => screen.getByLabelText(/Draft name/) as HTMLInputElement;

describe('DraftNameDialog', () => {
  afterEach(cleanup);

  it('given a new draft should offer the suggested name and send it', async () => {
    // Arrange
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    renderDialog(onSubmit);

    // Act
    fireEvent.click(screen.getByRole('button', { name: 'Create draft' }));

    // Assert
    expect(nameField().value).toBe('Draft 2 from v1.0.0');
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith('Draft 2 from v1.0.0'));
  });

  it('given a name another draft has should refuse it without sending', async () => {
    // Arrange
    const onSubmit = vi.fn();
    renderDialog(onSubmit);

    // Act
    fireEvent.change(nameField(), { target: { value: ' draft FROM v1.0.0 ' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create draft' }));

    // Assert
    expect(await screen.findByText('Another draft of this action is already named draft FROM v1.0.0.')).toBeTruthy();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('given a rename keeping its own name should accept it', async () => {
    // Arrange
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    renderDialog(onSubmit, 'd1');

    // Act
    fireEvent.change(nameField(), { target: { value: 'Draft from v1.0.0' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create draft' }));

    // Assert
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith('Draft from v1.0.0'));
  });

  it('given the server refuses the name should show its message', async () => {
    // Arrange
    renderDialog(vi.fn().mockRejectedValue({
      status: 400,
      message: 'A draft of this action is already named "Taken": choose another name.',
    }));

    // Act
    fireEvent.change(nameField(), { target: { value: 'Taken' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create draft' }));

    // Assert
    expect(await screen.findByText('A draft of this action is already named "Taken": choose another name.')).toBeTruthy();
  });

  it('given an empty name should ask for one', async () => {
    // Arrange
    const onSubmit = vi.fn();
    renderDialog(onSubmit);

    // Act
    fireEvent.change(nameField(), { target: { value: '   ' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create draft' }));

    // Assert
    expect(await screen.findByText('A draft needs a name.')).toBeTruthy();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});
