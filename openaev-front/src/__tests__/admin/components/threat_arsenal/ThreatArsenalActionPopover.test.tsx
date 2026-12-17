import '@testing-library/jest-dom/vitest';

import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { type ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import ThreatArsenalActionPopover from '../../../../admin/components/threat_arsenal/ThreatArsenalActionPopover';
import { anAction, renderInApp } from './threatArsenalTestUtils';

const mocks = vi.hoisted(() => ({
  customize: vi.fn(),
  fetchAction: vi.fn(),
  fetchCustomization: vi.fn(),
  fetchVersions: vi.fn(),
  reject: vi.fn(),
  reopen: vi.fn(),
}));

vi.mock('../../../../utils/utils', () => ({
  useIsFeatureEnabled: () => true,
  download: vi.fn(),
}));
vi.mock('../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: () => true }) }));
vi.mock('../../../../actions/threat_arsenals/threatArsenal-actions', () => ({
  customizeThreatArsenalAction: mocks.customize,
  fetchThreatArsenalAction: mocks.fetchAction,
  fetchThreatArsenalCustomization: mocks.fetchCustomization,
  fetchThreatArsenalVersions: mocks.fetchVersions,
  deleteThreatArsenalAction: vi.fn(),
  duplicateThreatArsenalAction: vi.fn(),
  exportThreatArsenalAction: vi.fn(),
  updateThreatArsenalAction: vi.fn(),
  rejectThreatArsenalAction: mocks.reject,
  reopenThreatArsenalAction: mocks.reopen,
  fetchThreatArsenalUsages: () => Promise.resolve({
    data: {
      payload_usages: [],
      payload_usages_hidden_count: 0,
    },
  }),
}));
vi.mock('../../../../admin/components/threat_arsenal/revocation/usePayloadRevocation', () => ({
  default: () => ({
    canRevoke: false,
    revocable: [],
    liftable: [],
    revocation: null,
    openRevocation: vi.fn(),
    closeRevocation: vi.fn(),
    revocationDone: vi.fn(),
  }),
}));
vi.mock('../../../../admin/components/threat_arsenal/revocation/PayloadRevokeDialog', () => ({ default: () => null }));
vi.mock('../../../../admin/components/threat_arsenal/revocation/PayloadLiftDialog', () => ({ default: () => null }));
vi.mock('../../../../admin/components/threat_arsenal/versions/useAfterNewVersion', () => ({ default: () => vi.fn() }));
vi.mock('../../../../admin/components/threat_arsenal/approval/useApprovalDecisionError', () => ({ default: () => vi.fn() }));
vi.mock('../../../../components/common/Drawer', () => ({
  default: ({ open, title, children }: {
    open: boolean;
    title: string;
    children: ReactNode;
  }) => (open ? <section aria-label={title}>{children}</section> : null),
}));
vi.mock('../../../../admin/components/threat_arsenal/ThreatArsenalActionForm', () => ({ default: ({ filigranValues }: { filigranValues?: object }) => <form aria-label={filigranValues ? 'Customized copy form' : 'Action form'} /> }));

vi.mock('../../../../admin/components/integrations/injectors/injector_contracts/InjectorContractForm', () => ({ default: () => null }));

// Radix opens its menu on `pointerdown`, and jsdom implements neither PointerEvent nor pointer capture.
const openMenu = () => {
  const trigger = screen.getByRole('button', { name: 'More actions' });
  fireEvent.pointerDown(trigger, {
    button: 0,
    ctrlKey: false,
  });
  fireEvent.click(trigger);
};

describe('ThreatArsenalActionPopover', () => {
  beforeEach(() => {
    mocks.fetchAction.mockResolvedValue({ data: { action_labels: { en: 'Mimikatz (customized)' } } });
    mocks.fetchCustomization.mockResolvedValue({ data: { customization_base_action_id: 'filigran-action' } });
    mocks.fetchVersions.mockResolvedValue({ data: [] });
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  describe('Customize', () => {
    it('given_aFiligranVersion_should_createTheCopyAndOpenItsEditDrawer', async () => {
      // Arrange
      const copy = anAction({
        injector_contract_id: 'copy-action',
        action_labels: { en: 'Mimikatz (customized)' },
        action_payload_customized: true,
        action_payload: { payload_id: 'copy-payload' },
      });
      mocks.customize.mockResolvedValue({ data: copy });
      const onDuplicate = vi.fn();
      renderInApp(<ThreatArsenalActionPopover action={anAction({ action_payload_managed: true })} onDuplicate={onDuplicate} />);
      openMenu();

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Customize' }));

      // Assert
      await waitFor(() => expect(onDuplicate).toHaveBeenCalledWith(copy));
      expect(mocks.customize).toHaveBeenCalledWith('action-v2');
      expect(await screen.findByRole('region', { name: 'Customize · Mimikatz (customized)' })).toBeInTheDocument();
      expect(await screen.findByRole('form', { name: 'Customized copy form' })).toBeInTheDocument();
      expect(mocks.fetchAction).toHaveBeenCalledWith('copy-action');
    });

    it.each([
      ['a local action', anAction()],
      ['a revoked Filigran version', anAction({
        action_payload_managed: true,
        action_payload_revoked: true,
      })],
    ])('given_%s_should_notOfferIt', (_, action) => {
      // Arrange
      renderInApp(<ThreatArsenalActionPopover action={action} />);

      // Act
      openMenu();

      // Assert
      expect(screen.getByRole('menuitem', { name: 'Export' })).toBeInTheDocument();
      expect(screen.queryByRole('menuitem', { name: 'Customize' })).toBeNull();
    });
  });

  describe('Edit customization', () => {
    it('given_aRevokedCopy_should_showItsRevocationAboveTheForm', async () => {
      // Arrange
      mocks.fetchVersions.mockResolvedValue({
        data: [{
          payload_action_id: 'action-v2',
          payload_revoked: true,
          payload_revoked_by_catalogue: true,
          payload_revocation_reason: 'Unsafe',
        }],
      });
      const copy = anAction({
        action_injector_type: 'openaev_implant',
        action_payload_customized: true,
        action_payload_revoked: true,
      });
      renderInApp(<ThreatArsenalActionPopover action={copy} />);
      openMenu();

      // Act
      fireEvent.click(screen.getByRole('menuitem', { name: 'Edit customization' }));

      // Assert
      const drawer = await screen.findByRole('region', { name: 'Customize · Mimikatz' });
      expect(await within(drawer).findByText('Revoked by Filigran')).toBeInTheDocument();
      expect(within(drawer).getByText('Reason: Unsafe')).toBeInTheDocument();
      expect(mocks.fetchVersions).toHaveBeenCalledWith('action-v2');
    });
  });

  describe('Approval', () => {
    it('given_aPendingVersion_should_offerToRejectIt_andRejectWithTheReason', async () => {
      // Arrange
      mocks.fetchVersions.mockResolvedValue({
        data: [{
          payload_action_id: 'action-v2',
          payload_id: 'payload-v2',
          payload_version: '2',
          payload_is_latest: true,
          payload_revoked: false,
          payload_approval_status: 'PENDING',
        }],
      });
      mocks.reject.mockResolvedValue({
        data: {
          action_id: 'action-v2',
          action_approval_status: 'REJECTED',
        },
      });
      const onUpdate = vi.fn();
      renderInApp(<ThreatArsenalActionPopover action={anAction()} onUpdate={onUpdate} />);
      openMenu();

      // Act
      fireEvent.click(await screen.findByRole('menuitem', { name: 'Reject' }));
      fireEvent.change(await screen.findByRole('textbox'), { target: { value: 'Unsafe command' } });
      fireEvent.click(screen.getByRole('button', { name: 'Reject' }));

      // Assert
      await waitFor(() => expect(mocks.reject).toHaveBeenCalledWith('action-v2', { approval_reason: 'Unsafe command' }, false));
      await waitFor(() => expect(onUpdate).toHaveBeenCalledWith(expect.objectContaining({ action_payload: expect.objectContaining({ payload_approval_status: 'REJECTED' }) })));
      expect(screen.queryByRole('menuitem', { name: 'Move to pending approval' })).toBeNull();
    });

    it('given_noVersionAnApproverCanDecideOn_should_offerNoApprovalAction', async () => {
      // Arrange
      mocks.fetchVersions.mockResolvedValue({
        data: [{
          payload_action_id: 'action-v2',
          payload_id: 'payload-v2',
          payload_version: '2',
          payload_is_latest: true,
          payload_revoked: true,
          payload_approval_status: 'APPROVED',
        }],
      });
      renderInApp(<ThreatArsenalActionPopover action={anAction()} />);

      // Act
      openMenu();

      // Assert
      await waitFor(() => expect(mocks.fetchVersions).toHaveBeenCalledWith('action-v2'));
      expect(screen.queryByRole('menuitem', { name: 'Reject' })).toBeNull();
      expect(screen.queryByRole('menuitem', { name: 'Move to pending approval' })).toBeNull();
    });
  });
});
