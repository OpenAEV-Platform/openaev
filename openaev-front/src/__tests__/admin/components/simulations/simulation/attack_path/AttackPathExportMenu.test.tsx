import '@testing-library/jest-dom/vitest';

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import AttackPathExportMenu from '../../../../../../admin/components/simulations/simulation/attack_path/AttackPathExportMenu';
import { type AttackPathEndpointRow } from '../../../../../../admin/components/simulations/simulation/attack_path/AttackPathTableView';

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

const endpointRow = (nodeId: string, label: string, chokepointScore: number): AttackPathEndpointRow => ({
  nodeId,
  ref: nodeId,
  label,
  score: chokepointScore,
  chokepointScore,
  findingCounts: { port: chokepointScore },
});

interface RenderOptions {
  hasExecutions?: boolean;
  rows?: AttackPathEndpointRow[];
  view?: 'graph' | 'table';
  onExportPng?: () => void;
}

const renderMenu = ({ hasExecutions = true, rows = [endpointRow('n-1', 'web-01', 2)], view = 'graph', onExportPng = vi.fn() }: RenderOptions = {}) => render(
  <AttackPathExportMenu
    simulationId="sim-1"
    hasExecutions={hasExecutions}
    chokepointRows={rows}
    chokepointTypeColumns={['port']}
    view={view}
    onExportPng={onExportPng}
    exportingPng={false}
  />,
);

// Radix opens its menu on `pointerdown`, and jsdom implements neither PointerEvent nor pointer capture.
const openMenu = () => {
  const trigger = screen.getByRole('button', { name: 'Export' });
  fireEvent.pointerDown(trigger, {
    button: 0,
    ctrlKey: false,
  });
  fireEvent.click(trigger);
};

const item = (name: RegExp) => screen.getByRole('menuitem', { name });

describe('AttackPathExportMenu', () => {
  beforeEach(() => {
    mocks.isValidated = true;
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  describe('results', () => {
    it('downloads the results file under the name the server gives', async () => {
      // Arrange
      mocks.exportAttackPathResults.mockResolvedValue({
        data: 'csv',
        headers: {
          'content-disposition': 'attachment; filename=Simulation_results_202612110700_TLP-CLEAR.csv',
          'content-type': 'text/csv',
        },
      });
      renderMenu();
      openMenu();

      // Act
      fireEvent.click(item(/Results \(CSV\)/));

      // Assert
      expect(mocks.exportAttackPathResults).toHaveBeenCalledWith('sim-1');
      await waitFor(() => expect(mocks.download).toHaveBeenCalledWith('csv', 'Simulation_results_202612110700_TLP-CLEAR.csv', 'text/csv'));
    });

    it('opens the Enterprise Edition dialog instead of exporting without a validated licence', () => {
      // Arrange
      mocks.isValidated = false;
      renderMenu();
      openMenu();

      // Act
      fireEvent.click(item(/Results \(CSV\)/));

      // Assert
      expect(mocks.openDialog).toHaveBeenCalled();
      expect(mocks.exportAttackPathResults).not.toHaveBeenCalled();
    });

    it('is disabled, with its reason, while the simulation has no executions', () => {
      // Arrange
      renderMenu({ hasExecutions: false });

      // Act
      openMenu();

      // Assert
      expect(item(/Results \(CSV\)/)).toHaveAttribute('aria-disabled', 'true');
      expect(item(/Results \(CSV\)/)).toHaveAccessibleName(/Available once the simulation has executions/);
    });
  });

  describe('chokepoints', () => {
    it('downloads the exposed endpoints in chokepoint rank order', () => {
      // Arrange
      renderMenu({ rows: [endpointRow('n-1', 'low-host', 1), endpointRow('n-2', 'top-host', 5)] });
      openMenu();

      // Act
      fireEvent.click(item(/Chokepoints \(CSV\)/));

      // Assert
      expect(mocks.download).toHaveBeenCalledWith(
        [
          '"Rank","Endpoint","IP","Criticality","Total findings","Chokepoint score","port"',
          '"1","top-host","","Unknown","5","5","5"',
          '"2","low-host","","Unknown","1","1","1"',
        ].join('\n'),
        'attack-path-chokepoints.csv',
        'text/csv;charset=utf-8;',
      );
    });

    it('is disabled when no endpoint is exposed', () => {
      // Arrange
      renderMenu({ rows: [] });

      // Act
      openMenu();

      // Assert
      expect(item(/Chokepoints \(CSV\)/)).toHaveAttribute('aria-disabled', 'true');
    });
  });

  describe('graph image', () => {
    it('asks the canvas for the PNG in the graph view', () => {
      // Arrange
      const onExportPng = vi.fn();
      renderMenu({ onExportPng });
      openMenu();

      // Act
      fireEvent.click(item(/Graph image \(PNG\)/));

      // Assert
      expect(onExportPng).toHaveBeenCalled();
    });

    it('stays in the menu, disabled with its reason, in the table view', () => {
      // Arrange
      renderMenu({ view: 'table' });

      // Act
      openMenu();

      // Assert
      expect(item(/Graph image \(PNG\)/)).toHaveAttribute('aria-disabled', 'true');
      expect(item(/Graph image \(PNG\)/)).toHaveAccessibleName(/Graph view only/);
    });
  });
});
