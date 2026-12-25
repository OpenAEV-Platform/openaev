import * as fs from 'node:fs';
import path from 'node:path';

import { type APIRequestContext, type PlaywrightWorkerArgs } from '@playwright/test';

import { type Persona, PERSONAS } from './personas';
import appUrl from './url';

// Path to the persisted Playwright storage state (cookies + localStorage) of a persona.
export const authFile = (persona: Persona) => `tests_e2e/.auth/${persona}.json`;

/**
 * Reads the XSRF-TOKEN cookie value from a stored auth state.
 * auth.setup.ts ensures this cookie is present after login.
 */
const readCsrfToken = (file: string): string | null => {
  try {
    const state = JSON.parse(fs.readFileSync(file, 'utf-8'));
    const cookie = (state.cookies ?? []).find(
      (c: {
        name: string;
        value: string;
      }) => c.name === 'XSRF-TOKEN',
    );
    return cookie ? decodeURIComponent(cookie.value) : null;
  } catch {
    return null;
  }
};

/**
 * API context logged in as `persona`. Playwright sends the XSRF-TOKEN *cookie*
 * from the storage state, but the double-submit pattern also requires the
 * matching *header*.
 */
export const newRequestContextAs = (playwright: PlaywrightWorkerArgs['playwright'], persona: Persona) => {
  const file = authFile(persona);
  const token = readCsrfToken(file);
  return playwright.request.newContext({
    storageState: file,
    extraHTTPHeaders: token ? { 'X-XSRF-TOKEN': token } : {},
  });
};

/**
 * The login endpoint is CSRF-ignored so no XSRF-TOKEN cookie exists yet.
 * Any POST goes through CsrfFilter, and its response (even a 403) sets the
 * XSRF-TOKEN cookie, which storageState() then persists.
 */
export const fetchCsrfCookie = async (request: APIRequestContext) => {
  await request.post('/api/scenarios/search', { data: {} });
};

type LocalStorageEntry = {
  name: string;
  value: string;
};

/**
 * Logs a user in through the API and returns its session, with the XSRF-TOKEN cookie. The login starts from a blank
 * state: by default a context takes the test's, the admin session, and logging in from it would end that session.
 * An API context has no page, but it keeps the origins of its initial storage state and writes them back:
 * `localStorage` entries land in the state as if the browser had set them on the app origin.
 */
const loginStorageState = async (
  playwright: PlaywrightWorkerArgs['playwright'],
  email: string,
  password: string,
  localStorage: LocalStorageEntry[] = [],
) => {
  const request = await playwright.request.newContext({
    storageState: {
      cookies: [],
      origins: [{
        origin: new URL(appUrl()).origin,
        localStorage,
      }],
    },
  });
  try {
    const response = await request.post('/api/login', {
      data: {
        login: email,
        password,
      },
    });
    if (!response.ok()) {
      throw new Error(`Failed to log in as ${email}: ${response.status()} - ${await response.text()}`);
    }
    await fetchCsrfCookie(request);
    return await request.storageState();
  } finally {
    await request.dispose();
  }
};

/**
 * API context logged in as a user that is not a persona (a user a suite creates for itself), with the
 * X-XSRF-TOKEN header the double-submit check needs.
 */
export const newRequestContextForUser = async (
  playwright: PlaywrightWorkerArgs['playwright'],
  email: string,
  password: string,
) => {
  const storageState = await loginStorageState(playwright, email, password);
  const token = storageState.cookies.find(c => c.name === 'XSRF-TOKEN')?.value;
  return playwright.request.newContext({
    storageState,
    extraHTTPHeaders: token ? { 'X-XSRF-TOKEN': decodeURIComponent(token) } : {},
  });
};

/** Logs `persona` in through the API and saves its session to its auth file. */
export const loginWithApi = async (
  playwright: PlaywrightWorkerArgs['playwright'],
  persona: Persona,
  localStorage: LocalStorageEntry[] = [],
) => {
  const { email, password } = PERSONAS[persona];
  const storageState = await loginStorageState(playwright, email, password, localStorage);
  fs.mkdirSync(path.dirname(authFile(persona)), { recursive: true });
  fs.writeFileSync(authFile(persona), JSON.stringify(storageState, null, 2));
};
