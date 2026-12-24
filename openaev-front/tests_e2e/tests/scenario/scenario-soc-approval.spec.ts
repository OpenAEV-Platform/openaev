import { expect } from '@playwright/test';

import SecurityCoverageApiHelpers from '../../api-helpers/SecurityCoverageApiHelpers';
import { test } from '../../fixtures';
import { disableAnimations } from '../../utils/animations';
import { tenantUrl } from '../../utils/url';

const RULE_LABEL = 'Require SOC approval for scenarios from OpenCTI Security Coverages';

// The rule is a setting of the default tenant: the tests change it one after the other.
test.describe.configure({ mode: 'serial' });

test.describe('Scenario - SOC approval of scenarios from OpenCTI Security Coverages', () => {
  // Turning the rule on or off needs an Enterprise Edition licence. The nightly CI also runs without one.
  const skipInCiWithoutLicense = Boolean(process.env.CI) && !process.env.OPENAEV_APPLICATION_LICENSE;
  if (skipInCiWithoutLicense) {
    test.skip(true, 'Enterprise Edition licence required');
  }

  test.afterAll(async ({ request }) => {
    await new SecurityCoverageApiHelpers(request).setSocApproval(false);
  });

  test.describe('Settings page', () => {
    test('should save the rule when the toggle changes', async ({ page, request }) => {
      // Arrange
      await new SecurityCoverageApiHelpers(request).setSocApproval(false);
      await disableAnimations(page);
      await page.goto(tenantUrl('/admin/settings/customization/security_coverage'));
      const toggle = page.getByRole('switch', {
        name: RULE_LABEL,
        exact: true,
      });
      await expect(toggle).not.toBeChecked();

      // Act
      await toggle.click();
      await expect(toggle).toBeEnabled();
      await page.reload();

      // Assert
      await expect(page.getByRole('switch', {
        name: RULE_LABEL,
        exact: true,
      })).toBeChecked();
    });

    test('should reach the page from the customization menu', async ({ page }) => {
      // Arrange
      await page.goto(tenantUrl('/admin/settings/customization/notifiers'));

      // Act
      await page.getByRole('menuitem', {
        name: 'Security Coverage',
        exact: true,
      }).click();

      // Assert
      await expect(page).toHaveURL(/\/admin\/settings\/customization\/security_coverage$/);
      await expect(page.getByRole('switch', {
        name: RULE_LABEL,
        exact: true,
      })).toBeVisible();
    });
  });
});
