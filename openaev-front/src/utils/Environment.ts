import { type ReactNode, useMemo } from 'react';
import { useLocation } from 'react-router';
import { Subject, timer } from 'rxjs';
import { debounce } from 'rxjs/operators';

import type { PlatformSettings } from './api-types';
import { pick } from './object';

export interface Message {
  type: 'error' | 'message';
  text: ReactNode;
  sticky?: boolean;
}

// Service bus
const MESSENGER$ = new Subject<Message[]>().pipe(debounce(() => timer(500)));
export type ArianeChatMode = 'sidebar' | 'floating' | 'fullscreen';

export const MESSAGING$ = {
  messages: MESSENGER$,
  notifyError: (text: ReactNode, sticky = false) => (MESSENGER$ as Subject<Message[]>).next([{
    type: 'error',
    text,
    sticky,
  }]),
  notifySuccess: (text: ReactNode) => (MESSENGER$ as Subject<Message[]>).next([{
    type: 'message',
    text,
  }]),
  toggleNav: new Subject<void>(),
  redirect: new Subject<string>(),
  refreshMe: new Subject<void>(),
  refreshHealthchecks: new Subject<void>(),
  refreshNewsFeedUnreadCount: new Subject<void>(),
  toggleArianeChat: new Subject<void>(),
  setArianeChatMode: new Subject<ArianeChatMode>(),
};

// Default application exception.
export class ApplicationError extends Error {
  data: unknown;

  constructor(errors: unknown) {
    super();
    this.data = errors;
  }
}

export const useQueryParameter = (parameters: string[]): (string | null)[] => {
  const { search } = useLocation();
  const query = useMemo(() => new URLSearchParams(search), [search]);
  return parameters.map(p => query.get(p));
};

const DEMO_PLATFORM_URL = 'https://demo.openaev.io';
export const isDemoInstance = (settings: PlatformSettings) => {
  // TODO: Replace this hardcoded URL check with checking a platform setting (e.g. DEMO_MODE=true)
  return settings.platform_base_url === DEMO_PLATFORM_URL;
};

export const XTM_HUB_DEFAULT_URL = 'https://hub.filigran.io';

// Network
const isEmptyPath = !window.BASE_PATH;
const contextPath = isEmptyPath || window.BASE_PATH === '/' ? '' : window.BASE_PATH;
export const APP_BASE_PATH = isEmptyPath || contextPath?.startsWith('/') ? contextPath : `/${contextPath}`;

export const fileUri = (fileImport: string): string => `${APP_BASE_PATH}${fileImport}`; // No slash here, will be replaced by the builder

// Export
// A spreadsheet runs a cell starting with one of these as a formula: a quote in front makes it text.
// A value starting with quotes in front of one of them gets one more: the CSV imports of the backend
// take one quote off such a value.
export const neutraliseCsvFormula = (value: string): string => (/^'*[=+\-@\t\r\n]/.test(value) ? `'${value}` : value);

// The text of a number holds no formula: it is written as it is.
const escape = (value: unknown): string | undefined => {
  if (value === null || value === undefined) {
    return undefined;
  }
  const text = typeof value === 'number' ? value.toString() : neutraliseCsvFormula(value.toString());
  return text.replaceAll('"', '""').replaceAll('\n', '\\n');
};

type TagsMap = Record<string, { tag_name?: string } | undefined>;
type OrganizationsMap = Record<string, { organization_name?: string } | undefined>;
type ExercisesMap = Record<string, { exercise_name?: string } | undefined>;
type ScenariosMap = Record<string, { scenario_name?: string } | undefined>;

export const exportData = <T extends object>(
  type: string,
  keys: string[],
  data: T[],
  tagsMap: TagsMap = {},
  organizationsMap: OrganizationsMap = {},
  exercisesMap: ExercisesMap = {},
  scenariosMap: ScenariosMap = {},
): Record<string, string | undefined>[] => {
  return data
    .map(d => pick(d as Record<string, unknown>, keys) as Record<string, unknown>)
    .map((d) => {
      let entry = d;

      if (entry[`${type}_type`] === null) {
        entry[`${type}_type`] = 'deleted';
      }

      const tagsKey = `${type}_tags`;
      if (entry[tagsKey]) {
        entry = {
          ...entry,
          [tagsKey]: (entry[tagsKey] as string[]).map(t => tagsMap[t]?.tag_name).filter(x => !!x),
        };
      }

      const exercisesKey = `${type}_exercises`;
      if (entry[exercisesKey]) {
        entry = {
          ...entry,
          [exercisesKey]: (entry[exercisesKey] as string[]).map(e => exercisesMap[e]?.exercise_name).filter(x => !!x),
        };
      }

      const scenariosKey = `${type}_scenarios`;
      if (entry[scenariosKey]) {
        entry = {
          ...entry,
          [scenariosKey]: (entry[scenariosKey] as string[]).map(e => scenariosMap[e]?.scenario_name).filter(x => !!x),
        };
      }

      const orgKey = `${type}_organization`;
      if (entry[orgKey]) {
        entry = {
          ...entry,
          [orgKey]: organizationsMap[entry[orgKey] as string]?.organization_name || '',
        };
      }

      if (entry.inject_content) {
        entry = {
          ...entry,
          inject_content: JSON.stringify(entry.inject_content),
        };
      }
      return Object.fromEntries(Object.entries(entry).map(([key, value]) => [key, escape(value)])) as Record<string, string | undefined>;
    });
};
