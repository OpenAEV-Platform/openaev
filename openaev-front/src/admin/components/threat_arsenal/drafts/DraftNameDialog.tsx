import { Button, Dialog, DialogBody, DialogContent, DialogFooter, DialogTitle, Input } from '@filigran/design-system';
import { type FunctionComponent, useEffect, useState } from 'react';

import { useFormatter } from '../../../../components/i18n';
import { type PayloadDraftOutput } from '../../../../utils/api-types';
import { isDraftNameTaken } from './draftSelection';

export const DRAFT_NAME_MAX_LENGTH = 100;

interface Props {
  open: boolean;
  title: string;
  // The name offered when the dialog opens: a unique suggestion, or the draft's current name.
  initialName: string;
  // The action's drafts, so a name already used is refused before it is sent.
  drafts: PayloadDraftOutput[];
  // The draft being renamed: its own name does not count as taken.
  exceptDraftId?: string;
  submitLabel: string;
  onClose: () => void;
  // Rejects with the server's message when the name is refused.
  onSubmit: (name: string) => Promise<void>;
}

/** Names a draft when it is started, or renames it: unique among the drafts of the action. */
const DraftNameDialog: FunctionComponent<Props> = ({ open, title, initialName, drafts, exceptDraftId, submitLabel, onClose, onSubmit }) => {
  const { t } = useFormatter();
  const [name, setName] = useState(initialName);
  const [error, setError] = useState<string | undefined>(undefined);
  const [saving, setSaving] = useState(false);
  useEffect(() => {
    if (open) {
      setName(initialName);
      setError(undefined);
    }
  }, [open, initialName]);

  const submit = async () => {
    const trimmed = name.trim();
    if (!trimmed) {
      setError(t('A draft needs a name.'));
      return;
    }
    if (isDraftNameTaken(drafts, trimmed, exceptDraftId)) {
      setError(t('Another draft of this action is already named {name}.', { name: trimmed }));
      return;
    }
    setSaving(true);
    try {
      await onSubmit(trimmed);
    } catch (e) {
      const message = (e as { message?: string } | undefined)?.message;
      setError(message || t('Another draft of this action is already named {name}.', { name: trimmed }));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={next => !next && onClose()}>
      <DialogContent size="sm">
        <DialogTitle>{title}</DialogTitle>
        <DialogBody>
          <form
            id="draft-name-form"
            onSubmit={(event) => {
              event.preventDefault();
              submit();
            }}
          >
            <Input
              label={t('Draft name')}
              required
              value={name}
              maxLength={DRAFT_NAME_MAX_LENGTH}
              error={error}
              onChange={(event) => {
                setName(event.target.value);
                setError(undefined);
              }}
            />
          </form>
        </DialogBody>
        <DialogFooter>
          <Button priority="secondary" onClick={onClose}>{t('Cancel')}</Button>
          <Button type="submit" form="draft-name-form" loading={saving}>{submitLabel}</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
};

export default DraftNameDialog;
