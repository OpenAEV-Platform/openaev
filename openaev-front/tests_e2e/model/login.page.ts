import { type Page } from '@playwright/test';

class LoginPage {
  constructor(private page: Page) {
  }

  getLoginPage() {
    return this.page.getByTestId('login-page');
  }

  getLoginInput() {
    return this.page.getByLabel('Login');
  }

  getPasswordInput() {
    // Exact: the library password field also holds a "Display the password" button
    return this.page.getByLabel('Password', { exact: true });
  }

  getSignInButton() {
    return this.page.getByRole('button', { name: 'Sign in' });
  }
}

export default LoginPage;
