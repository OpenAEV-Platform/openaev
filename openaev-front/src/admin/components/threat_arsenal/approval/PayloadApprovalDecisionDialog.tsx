import { Button, Textarea } from '@filigran/design-system';
import { type FunctionComponent, useEffect, useState } from 'react';

import { rejectThreatArsenalAction, reopenThreatArsenalAction } from '../../../../actions/threat_arsenals/threatArsenal-actions';
import { useFormatter } from '../../../../components/i18n';
import { type PayloadVersionOutput } from '../../../../utils/api-types';
import { type Error as ApiError } from '../../../../utils/error/errorHandlerUtil';
import PayloadVersionDialog from '../revocation/PayloadVersionDialog';
import useVersionAction from '../revocation/useVersionAction';
import { APPROVAL_COMMENT_MAX_LENGTH, type ApprovalDecision } from './approvalStatusUtils';
import useApprovalDecisionError from './useApprovalDecisionError';

interface Props {
  open: boolean;
  decision: ApprovalDecision;
  name: string;
  versions: PayloadVersionOutput[];
  currentPayloadId: string;
  onClose: () => void;
  onDone: (version: PayloadVersionOutput) => void;
}

// An approver takes a decision back, on the version they pick: reject it (a reason is required), or move it back to pending approval.
const PayloadApprovalDecisionDialog: FunctionComponent<Props> = ({ open, decision, name, versions, currentPayloadId, onClose, onDone }) => {
  const { t } = useFormatter();
  const onDecisionError = useApprovalDecisionError();
  const [text, setText] = useState('');
  useEffect(() => {
    if (open) setText('');
  }, [open]);
  const { selected, setSelected, version, submitting, submit } = useVersionAction({
    open,
    versions,
    currentPayloadId,
    onDone,
  });
  const reject = decision === 'reject';

  const send = () => submit(chosen => (reject
    ? rejectThreatArsenalAction(chosen.payload_action_id, { approval_reason: text.trim() }, false)
    : reopenThreatArsenalAction(chosen.payload_action_id, { approval_comment: text.trim() || undefined }, false)
  ).catch((error: ApiError) => {
    if (error?.status === 403) onClose();
    onDecisionError(error);
    throw error;
  })).catch(() => undefined);

  return (
    <PayloadVersionDialog
      open={open}
      title={reject ? t('Reject') : t('Move to pending approval')}
      name={name}
      versions={versions}
      selected={selected}
      onSelect={setSelected}
      onClose={onClose}
      submit={(
        <Button
          type="button"
          variant={reject ? 'destructive' : undefined}
          loading={submitting}
          disabled={!version || (reject && !text.trim())}
          onClick={send}
        >
          {reject ? t('Reject') : t('Move to pending approval')}
        </Button>
      )}
    >
      <Textarea
        label={reject ? t('Reason') : t('Comment')}
        required={reject}
        minRows={2}
        maxLength={APPROVAL_COMMENT_MAX_LENGTH}
        value={text}
        onChange={event => setText(event.target.value)}
      />
    </PayloadVersionDialog>
  );
};

export default PayloadApprovalDecisionDialog;
