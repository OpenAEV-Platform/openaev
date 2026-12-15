import '@testing-library/jest-dom/vitest';

import { createTheme, ThemeProvider } from '@mui/material/styles';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import ActionTabs from '../../../../../../admin/components/chaining/logic/drawer/ActionTabs';
import { type Document, type ThreatArsenalAction, type ThreatArsenalActionFullOutput, type WorkflowActionDetailsOutput } from '../../../../../../utils/api-types';

const mocks = vi.hoisted(() => ({
  dispatch: vi.fn(),
  fetchDetails: vi.fn(),
  fetchDocuments: vi.fn(),
}));

vi.mock('../../../../../../actions/AttackPattern', () => ({ fetchAttackPatterns: vi.fn(() => ({ type: 'FETCH_ATTACK_PATTERNS' })) }));
vi.mock('../../../../../../actions/domains/domain-actions', () => ({ fetchDomains: vi.fn(() => ({ type: 'FETCH_DOMAINS' })) }));
vi.mock('../../../../../../actions/chaining/workflow-actions', () => ({
  fetchWorkflowActionDetails: mocks.fetchDetails,
  fetchWorkflowActionPayloadDocuments: mocks.fetchDocuments,
}));
vi.mock('../../../../../../utils/hooks', () => ({ useAppDispatch: () => mocks.dispatch }));
vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

// Pure mapping, not this component's concern: stubbed so the overview's `payload` prop traces
// back to a fixed field of the fetched details, without pulling in actionPayload.ts's own rules.
vi.mock('../../../../../../admin/components/threat_arsenal/utils/actionPayload', () => ({
  toPayload: (details: ThreatArsenalActionFullOutput) => ({ payload_id: details.action_id }),
}));

// The real overview is a heavy, unrelated component (own tests cover it): a stand-in renders the
// props ActionTabs feeds it, so assertions here stay about the wiring, not the overview's markup.
vi.mock('../../../../../../admin/components/threat_arsenal/ThreatArsenalActionOverview', () => ({
  default: ({ action, payload, providing, documentsMap, loading }: {
    action: { injector_contract_id: string };
    payload: { payload_id?: string } | null;
    providing?: string[];
    documentsMap?: Record<string, { document_name: string }>;
    loading: boolean;
  }) => (
    <div data-testid="overview">
      {[
        action.injector_contract_id,
        payload?.payload_id,
        (providing ?? []).join(','),
        Object.keys(documentsMap ?? {}).join(','),
        String(loading),
      ].join('|')}
    </div>
  ),
}));

const anAction = (overrides: Partial<ThreatArsenalAction> = {}): ThreatArsenalAction => ({
  action_attack_patterns_ids: [],
  action_domains_ids: [],
  action_grant_resource_id: 'contract-1',
  injector_contract_id: 'contract-1',
  injector_contract_updated_at: '2026-01-01T00:00:00Z',
  ...overrides,
});

const anActionDetails = (overrides: Partial<ThreatArsenalActionFullOutput> = {}): ThreatArsenalActionFullOutput => ({
  action_created_at: '2026-01-01T00:00:00Z',
  action_execution_arch: 'x86_64',
  action_id: 'contract-1',
  action_labels: { en: 'Run PowerShell' },
  action_source: 'MANUAL',
  action_status: 'VERIFIED',
  action_updated_at: '2026-01-01T00:00:00Z',
  action_providing: ['text'],
  ...overrides,
});

const aDetailsOutput = (overrides: Partial<WorkflowActionDetailsOutput> = {}): WorkflowActionDetailsOutput => ({
  action: anAction(),
  action_details: anActionDetails(),
  ...overrides,
});

const aDocument = (overrides: Partial<Document> = {}): Document => ({
  document_id: 'doc-1',
  document_name: 'evil.exe',
  document_type: 'application/octet-stream',
  ...overrides,
});

const theme = createTheme();

const renderActionTabs = () => render(
  <ThemeProvider theme={theme}>
    <ActionTabs workflowId="workflow-1" injectorContractId="contract-1" configuration={<div data-testid="config">Configuration form</div>} />
  </ThemeProvider>,
);

// Switches tabs the way the library activates them: on pointer down, not on click.
const openTab = (name: string) => fireEvent.mouseDown(screen.getByRole('tab', { name }));

describe('ActionTabs', () => {
  beforeEach(() => {
    mocks.fetchDetails.mockReset();
    mocks.fetchDocuments.mockReset();
    mocks.dispatch.mockReset();
    mocks.fetchDocuments.mockResolvedValue([]);
  });

  afterEach(() => {
    cleanup();
  });

  it('opens on the configuration tab and does not fetch the action details yet', () => {
    // Act
    renderActionTabs();

    // Assert
    expect(screen.getByTestId('config')).toBeVisible();
    expect(screen.getByRole('tab', { name: 'Action details' })).toBeTruthy();
    expect(mocks.fetchDetails).not.toHaveBeenCalled();
    expect(mocks.fetchDocuments).not.toHaveBeenCalled();
  });

  it('loads and shows the action details the first time its tab opens', async () => {
    // Arrange
    mocks.fetchDetails.mockResolvedValue(aDetailsOutput());
    mocks.fetchDocuments.mockResolvedValue([aDocument()]);
    renderActionTabs();

    // Act
    openTab('Action details');

    // Assert
    await waitFor(() => expect(screen.getByTestId('overview')).toBeInTheDocument());
    expect(mocks.fetchDetails).toHaveBeenCalledExactlyOnceWith('workflow-1', 'contract-1');
    expect(mocks.fetchDocuments).toHaveBeenCalledExactlyOnceWith('workflow-1', 'contract-1');
    // Attack pattern and domain chips resolve through the Redux maps.
    expect(mocks.dispatch).toHaveBeenCalledWith({ type: 'FETCH_ATTACK_PATTERNS' });
    expect(mocks.dispatch).toHaveBeenCalledWith({ type: 'FETCH_DOMAINS' });
    // action id, payload id (from the stubbed mapping), providing, document ids, loading flag.
    expect(screen.getByTestId('overview').textContent).toBe('contract-1|contract-1|text|doc-1|false');
  });

  it('shows no overview while the details are still loading, then shows it once they arrive', async () => {
    // Arrange
    let resolveDetails: (value: WorkflowActionDetailsOutput) => void = () => {};
    mocks.fetchDetails.mockImplementation(() => new Promise((resolve) => { resolveDetails = resolve; }));
    renderActionTabs();

    // Act
    openTab('Action details');

    // Assert: pending
    expect(screen.queryByTestId('overview')).toBeNull();

    // Act: resolves
    await act(async () => {
      resolveDetails(aDetailsOutput());
    });

    // Assert: shown
    await waitFor(() => expect(screen.getByTestId('overview')).toBeInTheDocument());
  });

  it('does not refetch when the details tab is left and reopened', async () => {
    // Arrange
    mocks.fetchDetails.mockResolvedValue(aDetailsOutput());
    renderActionTabs();
    openTab('Action details');
    await waitFor(() => expect(screen.getByTestId('overview')).toBeInTheDocument());

    // Act
    openTab('Action configuration');
    openTab('Action details');

    // Assert
    expect(mocks.fetchDetails).toHaveBeenCalledOnce();
    expect(mocks.fetchDocuments).toHaveBeenCalledOnce();
  });

  it('keeps the configuration panel mounted, only toggling which panel is visible', async () => {
    // Arrange
    mocks.fetchDetails.mockResolvedValue(aDetailsOutput());
    renderActionTabs();

    // Act
    openTab('Action details');
    await waitFor(() => expect(screen.getByTestId('overview')).toBeInTheDocument());

    // Assert: configuration stays in the document, just hidden
    expect(screen.getByTestId('config')).not.toBeVisible();

    // Act
    openTab('Action configuration');

    // Assert: details stay in the document, just hidden; configuration is visible again
    expect(screen.getByTestId('config')).toBeVisible();
    expect(screen.getByTestId('overview')).not.toBeVisible();
  });

  it('clears the details and stops loading when fetching them fails', async () => {
    // Arrange
    mocks.fetchDetails.mockRejectedValue(new Error('network error'));
    renderActionTabs();

    // Act
    openTab('Action details');

    // Assert: settles with no overview and no unhandled rejection
    await waitFor(() => expect(mocks.fetchDetails).toHaveBeenCalledOnce());
    await waitFor(() => expect(screen.queryByTestId('overview')).toBeNull());
  });
});
