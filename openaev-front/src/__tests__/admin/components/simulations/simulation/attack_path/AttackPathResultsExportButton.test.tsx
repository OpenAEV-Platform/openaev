import '@testing-library/jest-dom/vitest';

import { TooltipProvider } from '@filigran/design-system';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import AttackPathResultsExportButton from '../../../../../../admin/components/simulations/simulation/attack_path/AttackPathResultsExportButton';

const mocks = vi.hoisted(() => ({
  exportAttackPathResults: vi.fn(),
  download: vi.fn(),
  openDialog: vi.fn(),
  setEEFeatureDetectedInfo: vi.fn(),
  isValidated: true,
}));

vi.mock('../../../../../../actions/attack-path/attack-path-actions', () => ({ exportAttackPathResults: mocks.exportAttackPathResults }));

vi.mock('../../../../../../utils/utils', () => ({ download: mocks.download }));

vi.mock('../../../../../../utils/hooks/useEnterpriseEdition', () => ({
  default: () => ({
    isValidated: mocks.isValidated,
    openDialog: mocks.openDialog,
    setEEFeatureDetectedInfo: mocks.setEEFeatureDetectedInfo,
  }),
}));

vi.mock('../../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (s: string) => s }) }));

const renderButton = (disabled = false) => render(
  <TooltipProvider>
    <AttackPathResultsExportButton simulationId="sim-1" disabled={disabled} />
  </TooltipProvider>,
);

const button = () => screen.getByRole('button', { name: 'Export results as CSV' });

describe('AttackPathResultsExportButton', () => {
  beforeEach(() => {
    mocks.isValidated = true;
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('downloads the results file under the name the server gives', async () => {
    // Arrange
    mocks.exportAttackPathResults.mockResolvedValue({
      data: 'csv',
      headers: {
        'content-disposition': 'attachment; filename=Simulation_results_202612110700_TLP-CLEAR.csv',
        'content-type': 'text/csv',
      },
    });
    renderButton();

    // Act
    fireEvent.click(button());

    // Assert
    expect(mocks.exportAttackPathResults).toHaveBeenCalledWith('sim-1');
    await waitFor(() => expect(mocks.download).toHaveBeenCalledWith('csv', 'Simulation_results_202612110700_TLP-CLEAR.csv', 'text/csv'));
  });

  it('opens the Enterprise Edition dialog instead of exporting without a validated licence', () => {
    // Arrange
    mocks.isValidated = false;
    renderButton();

    // Act
    fireEvent.click(button());

    // Assert
    expect(mocks.openDialog).toHaveBeenCalled();
    expect(mocks.exportAttackPathResults).not.toHaveBeenCalled();
  });

  it('is disabled while the simulation has no executions', () => {
    // Arrange & Act
    renderButton(true);

    // Assert
    expect(button()).toBeDisabled();
  });
});
