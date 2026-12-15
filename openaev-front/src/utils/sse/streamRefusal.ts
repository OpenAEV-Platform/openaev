import { createIntl, createIntlCache } from 'react-intl';

import { LANG } from '../../components/AppIntlProvider';
import { MESSAGING$ } from '../Environment';
import { oaevLocaleMap } from '../locales';

export const REFUSED_STREAM_DELAY = 30000;
export const PROBE_TIMEOUT_MS = 5000;

const TOO_MANY_STREAMS = 'Too many live update connections are open for this account. Live updates will resume automatically.';
const cache = createIntlCache();

/**
 * An EventSource cannot read the status of a refused connection, so one request asks again. It is
 * aborted as soon as the status is read, when the caller aborts it, or after PROBE_TIMEOUT_MS: an
 * answer that does not come counts as not refused.
 */
export const isStreamRefused = async (url: string, signal?: AbortSignal): Promise<boolean> => {
  const controller = new AbortController();
  const onCallerAbort = () => controller.abort();
  signal?.addEventListener('abort', onCallerAbort);
  const timeoutId = setTimeout(() => controller.abort(), PROBE_TIMEOUT_MS);
  try {
    const response = await fetch(url, {
      credentials: 'include',
      headers: { Accept: 'text/event-stream' },
      signal: controller.signal,
    });
    return response.status === 429;
  } catch {
    return false;
  } finally {
    clearTimeout(timeoutId);
    signal?.removeEventListener('abort', onCallerAbort);
    controller.abort();
  }
};

export const notifyTooManyStreams = () => {
  const messages = oaevLocaleMap[LANG as keyof typeof oaevLocaleMap] ?? oaevLocaleMap.en;
  const intl = createIntl({
    locale: LANG,
    messages,
  }, cache);
  MESSAGING$.notifyError(intl.formatMessage({
    id: TOO_MANY_STREAMS,
    defaultMessage: TOO_MANY_STREAMS,
  }));
};
