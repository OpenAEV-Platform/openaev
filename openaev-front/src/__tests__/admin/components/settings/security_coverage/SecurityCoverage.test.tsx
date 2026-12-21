import '@testing-library/jest-dom/vitest';

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { type AxiosResponse } from 'axios';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { fetchSecurityCoverageSettings, updateSecurityCoverageSettings } from '../../../../../actions/settings/tenant-settings-action';
import CustomizationMenu from '../../../../../admin/components/settings/CustomizationMenu';
import SecurityCoverage from '../../../../../admin/components/settings/security_coverage/SecurityCoverage';
import { type RightMenuEntry } from '../../../../../components/common/menu/RightMenu';
import { type SecurityCoverageSettingsOutput } from '../../../../../utils/api-types';
import useEnterpriseEdition from '../../../../../utils/hooks/useEnterpriseEdition';
import { useAbility } from '../../../../../utils/permissions/permissionsContext';
import { useIsFeatureEnabled } from '../../../../../utils/utils';

const RULE_LABEL = 'Require SOC approval for scenarios from OpenCTI Security Coverages';

vi.mock('../../../../../components/i18n', () => ({ useFormatter: () => ({ t: (key: string) => key }) }));
vi.mock('../../../../../components/Breadcrumbs', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/common/entreprise_edition/EnterpriseEditionButton', () => ({ default: () => null }));
vi.mock('../../../../../admin/components/common/entreprise_edition/EEChip', () => ({ default: () => <span>EE</span> }));
vi.mock('../../../../../components/common/menu/RightMenu', () => ({
  default: ({ entries }: { entries: RightMenuEntry[] }) => (
    <ul>
      {entries.map(entry => (
        <li key={entry.label}>
          {entry.label}
          {entry.chip}
        </li>
      ))}
    </ul>
  ),
}));
vi.mock('../../../../../actions/settings/tenant-settings-action', () => ({
  fetchSecurityCoverageSettings: vi.fn(),
  updateSecurityCoverageSettings: vi.fn(),
}));
vi.mock('../../../../../utils/hooks/useEnterpriseEdition', () => ({ default: vi.fn() }));
vi.mock('../../../../../utils/hooks/useAuth', () => ({ default: () => ({ settings: {} }) }));
vi.mock('../../../../../utils/permissions/permissionsContext', () => ({ useAbility: vi.fn() }));
vi.mock('../../../../../utils/utils', async importOriginal => ({
  ...(await importOriginal<object>()),
  useIsFeatureEnabled: vi.fn(),
}));

const givenAccess = ({ enterprise = true, manage = true, access = true } = {}) => {
  vi.mocked(useEnterpriseEdition).mockReturnValue({ isValidated: enterprise } as ReturnType<typeof useEnterpriseEdition>);
  vi.mocked(useAbility).mockReturnValue({ can: (action: string) => (action === 'MANAGE' ? manage : access) } as unknown as ReturnType<typeof useAbility>);
};

const settingsResponse = (required: boolean) => ({ data: { security_coverage_require_soc_approval: required } }) as AxiosResponse<SecurityCoverageSettingsOutput>;

const givenStoredRule = (required: boolean) => {
  vi.mocked(fetchSecurityCoverageSettings).mockResolvedValue(settingsResponse(required));
};

describe('Security Coverage settings', () => {
  beforeEach(() => {
    vi.mocked(useIsFeatureEnabled).mockReturnValue(true);
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  describe('page', () => {
    it('shows the stored rule and saves it when the toggle changes', async () => {
      // Arrange
      givenAccess();
      givenStoredRule(false);
      vi.mocked(updateSecurityCoverageSettings).mockResolvedValue(settingsResponse(true));
      render(<SecurityCoverage />);
      const toggle = screen.getByRole('switch', { name: RULE_LABEL });
      await waitFor(() => expect(toggle).toBeEnabled());

      // Act
      fireEvent.click(toggle);

      // Assert
      expect(updateSecurityCoverageSettings).toHaveBeenCalledWith({ security_coverage_require_soc_approval: true });
      await waitFor(() => expect(toggle).toBeChecked());
      expect(toggle).toBeEnabled();
    });

    it('shows the rule back as it was when the save fails', async () => {
      // Arrange
      givenAccess();
      givenStoredRule(false);
      vi.mocked(updateSecurityCoverageSettings).mockRejectedValue(new Error('refused'));
      render(<SecurityCoverage />);
      const toggle = screen.getByRole('switch', { name: RULE_LABEL });
      await waitFor(() => expect(toggle).toBeEnabled());

      // Act
      fireEvent.click(toggle);

      // Assert
      await waitFor(() => expect(toggle).toBeEnabled());
      expect(toggle).not.toBeChecked();
    });

    it('keeps the toggle disabled until the stored rule is read', async () => {
      // Arrange
      givenAccess();
      let answer: (response: AxiosResponse<SecurityCoverageSettingsOutput>) => void = () => {};
      vi.mocked(fetchSecurityCoverageSettings).mockReturnValue(new Promise((resolve) => {
        answer = resolve;
      }));

      // Act
      render(<SecurityCoverage />);
      const toggle = screen.getByRole('switch', { name: RULE_LABEL });
      const beforeAnswer = (toggle as HTMLButtonElement).disabled;
      answer(settingsResponse(true));

      // Assert
      expect(beforeAnswer).toBe(true);
      await waitFor(() => expect(toggle).toBeEnabled());
      expect(toggle).toBeChecked();
    });

    it('keeps the toggle disabled when the stored rule cannot be read', async () => {
      // Arrange
      givenAccess();
      vi.mocked(fetchSecurityCoverageSettings).mockRejectedValue(new Error('unavailable'));

      // Act
      render(<SecurityCoverage />);

      // Assert
      await waitFor(() => expect(fetchSecurityCoverageSettings).toHaveBeenCalled());
      expect(screen.getByRole('switch', { name: RULE_LABEL })).toBeDisabled();
    });

    it('reads the rule again when the license becomes valid', async () => {
      // Arrange
      givenAccess({ enterprise: false });
      givenStoredRule(false);
      const { rerender } = render(<SecurityCoverage />);
      await waitFor(() => expect(fetchSecurityCoverageSettings).toHaveBeenCalledTimes(1));

      // Act
      givenAccess();
      givenStoredRule(true);
      rerender(<SecurityCoverage />);

      // Assert
      const toggle = screen.getByRole('switch', { name: RULE_LABEL });
      await waitFor(() => expect(toggle).toBeChecked());
      expect(fetchSecurityCoverageSettings).toHaveBeenCalledTimes(2);
      expect(toggle).toBeEnabled();
    });

    it('keeps the toggle read-only for a user who cannot manage the tenant settings', async () => {
      // Arrange
      givenAccess({ manage: false });
      givenStoredRule(true);

      // Act
      render(<SecurityCoverage />);

      // Assert
      const toggle = screen.getByRole('switch', { name: RULE_LABEL });
      await waitFor(() => expect(toggle).toBeChecked());
      expect(toggle).toBeDisabled();
    });

    it('shows the rule as off and read-only without Enterprise Edition', async () => {
      // Arrange
      givenAccess({ enterprise: false });
      givenStoredRule(true);

      // Act
      render(<SecurityCoverage />);

      // Assert
      await waitFor(() => expect(fetchSecurityCoverageSettings).toHaveBeenCalled());
      const toggle = screen.getByRole('switch', { name: RULE_LABEL });
      expect(toggle).not.toBeChecked();
      expect(toggle).toBeDisabled();
      expect(screen.getByText('Requiring a SOC approval is an Enterprise Edition feature.')).toBeInTheDocument();
    });
  });

  describe('customization menu', () => {
    it('lists the Security Coverage entry when the feature is on and the user can access the tenant settings', () => {
      // Arrange
      givenAccess();

      // Act
      render(<CustomizationMenu />);

      // Assert
      expect(screen.getByText('Security Coverage')).toBeInTheDocument();
      expect(screen.queryByText('EE')).toBeNull();
    });

    it('marks the Security Coverage entry as Enterprise Edition without a license', () => {
      // Arrange
      givenAccess({ enterprise: false });

      // Act
      render(<CustomizationMenu />);

      // Assert
      expect(screen.getByText('Security Coverage')).toBeInTheDocument();
      expect(screen.getByText('EE')).toBeInTheDocument();
    });

    it.each([
      ['the feature flag is off', false, true],
      ['the user cannot access the tenant settings', true, false],
    ])('hides the Security Coverage entry when %s', (_, featureEnabled, access) => {
      // Arrange
      vi.mocked(useIsFeatureEnabled).mockReturnValue(featureEnabled);
      givenAccess({ access });

      // Act
      render(<CustomizationMenu />);

      // Assert
      expect(screen.queryByText('Security Coverage')).toBeNull();
    });
  });
});
