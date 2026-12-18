import { expect } from '@playwright/test';

import { test } from '../../fixtures/baseFixtures';
import LoginPage from '../../model/login.page';
import MuiFormHelpers from '../../utils/MuiFormHelpers';
import appUrl from '../../utils/url';

test.describe('Login page', () => {
  test.use({
    storageState: {
      cookies: [],
      origins: [],
    },
  });

  test('should display the sign in button', async ({ page }) => {
    await page.goto(appUrl());

    const loginPage = new LoginPage(page);
    await expect(loginPage.getSignInButton()).toBeVisible();
  });

  test('should show the refusal under the login field when the credentials are refused', async ({ page }) => {
    // Arrange: an unknown user, so no real account collects failed attempts
    await page.goto(appUrl());
    const loginPage = new LoginPage(page);

    // Act
    await loginPage.getLoginInput().fill('e2e-unknown@openaev.io');
    await loginPage.getPasswordInput().fill('wrong-password');
    await loginPage.getSignInButton().click();

    // Assert
    await expect(MuiFormHelpers.getFieldError(loginPage.getLoginInput())).toHaveText('Invalid user or password');
    await expect(loginPage.getLoginPage()).toBeVisible();
  });
});
