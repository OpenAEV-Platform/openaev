import { TooltipProvider } from '@filigran/design-system';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({
  dispatch: vi.fn(),
  can: vi.fn(),
}));

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (value: string) => value }) }));

vi.mock('../../../../../utils/hooks', () => ({ useAppDispatch: () => mocks.dispatch }));

vi.mock('../../../../../utils/hooks/useDataLoader', () => ({
  default: (loader: () => void) => {
    loader();
  },
}));

vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ useAbility: () => ({ can: mocks.can }) }));

vi.mock('../../../../../actions/assets/securityPlatform-actions', () => ({ fetchSecurityPlatforms: () => ({ type: 'fetchSecurityPlatforms' }) }));

vi.mock('../../../../../actions/chaining/workflow-actions', () => ({ fetchWorkflowConfiguration: () => ({ type: 'fetchWorkflowConfiguration' }) }));

// A launched run whose frozen snapshot holds two platforms: they must stay visible without the capability.
vi.mock('../../../../../store', () => ({
  useHelper: (selector: (helper: unknown) => unknown) => selector({
    getSecurityPlatforms: () => [],
    getWorkflowConfiguration: () => ({
      workflow_security_platforms: [{
        security_platform_snapshot_id: 'platform-1',
        security_platform_snapshot_name: 'Platform 1',
        security_platform_snapshot_status: 'RESOLVED',
      }, {
        security_platform_snapshot_id: 'platform-2',
        security_platform_snapshot_name: 'Platform 2',
        security_platform_snapshot_status: 'RESOLVED',
      }],
    }),
  }),
}));

import SecurityPlatformIndicator from '../../../../../admin/components/simulations/simulation/SecurityPlatformIndicator';
import { ACTIONS, SUBJECTS } from '../../../../../utils/permissions/types';

const renderIndicator = (launched: boolean) => render(
  <ThemeProvider theme={createTheme()}>
    <TooltipProvider>
      <SecurityPlatformIndicator workflowId="workflow-1" launched={launched} />
    </TooltipProvider>
  </ThemeProvider>,
);

describe('SecurityPlatformIndicator (#9813)', () => {
  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  describe.each([true, false])('when the user can access security platforms: %s', (canAccess) => {
    it('loads them only then and still renders the platforms frozen at launch', () => {
      // Arrange
      mocks.can.mockReturnValue(canAccess);

      // Act
      const { container } = renderIndicator(true);

      // Assert
      expect(mocks.can).toHaveBeenCalledWith(ACTIONS.ACCESS, SUBJECTS.SECURITY_PLATFORMS);
      expect(mocks.dispatch.mock.calls.some(([action]) => action?.type === 'fetchSecurityPlatforms')).toBe(canAccess);
      expect(container.querySelector('svg')).not.toBeNull();
    });
  });

  it('given a draft simulation and no access to security platforms, should neither load nor show them', () => {
    // Arrange
    mocks.can.mockReturnValue(false);

    // Act
    const { container } = renderIndicator(false);

    // Assert
    expect(mocks.dispatch.mock.calls.some(([action]) => action?.type === 'fetchSecurityPlatforms')).toBe(false);
    expect(container.firstChild).toBeNull();
  });

  it('given several platforms, should widen the list beyond the default tooltip width (#10760)', async () => {
    // Arrange
    mocks.can.mockReturnValue(true);
    const { container } = renderIndicator(true);

    // Act
    fireEvent.focus(container.querySelector('svg')!.parentElement!);
    const tooltip = await screen.findByRole('tooltip');

    // Assert
    expect(tooltip.style.maxWidth).toBe('560px');
  });
});
