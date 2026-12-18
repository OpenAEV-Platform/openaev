/**
 * When the platform refuses the stream of an account, every tab of that account waits for the same
 * deadline before it opens one again. The deadline lives at module level, so it outlives the
 * connection objects that are closed and rebuilt around a refusal. It travels between open tabs on a
 * BroadcastChannel, and it is written to localStorage, so a tab loaded during the cooldown reads it
 * synchronously before its first open (a channel has no history). The limit counts streams per
 * account, whatever the tenant of the URL, so the deadline is keyed by the account scope only.
 *
 * Lifetime: the maps, the channels and the listeners live as long as the page, which serves one user,
 * so one entry per scope is kept and none is pruned. A deadline read from the channel or from storage
 * is ignored when it is not finite or further than MAX_DEADLINE_MS from now, and a deadline already
 * past is neither recorded nor reported.
 */
type RefusalListener = () => void;

const MAX_DEADLINE_MS = 60000;
const STORAGE_PREFIX = 'openaev-stream-refusal:';

const deadlines = new Map<string, number>();
const channels = new Map<string, BroadcastChannel>();
const listeners = new Map<string, Set<RefusalListener>>();

// A usable deadline, or undefined: finite values no further than MAX_DEADLINE_MS from now.
const usableDeadline = (until: unknown): number | undefined => {
  if (typeof until !== 'number' || !Number.isFinite(until)) return undefined;
  return until > Date.now() + MAX_DEADLINE_MS ? undefined : until;
};

const readStored = (scope: string): number => {
  try {
    const key = `${STORAGE_PREFIX}${scope}`;
    const raw = localStorage.getItem(key);
    if (raw === null) return 0;
    const usable = usableDeadline(Number(raw));
    if (usable === undefined) localStorage.removeItem(key);
    return usable ?? 0;
  } catch {
    // Storage is unavailable (blocked by the browser): only the channel carries the deadline.
    return 0;
  }
};

const writeStored = (scope: string, until: number): void => {
  try {
    localStorage.setItem(`${STORAGE_PREFIX}${scope}`, String(until));
  } catch {
    // Storage is unavailable: the channel carries the deadline.
  }
};

const record = (scope: string, received: unknown): void => {
  const until = usableDeadline(received);
  // A message delivered late (a suspended tab) can carry a deadline that has already passed.
  if (until === undefined || until <= Math.max(Date.now(), deadlines.get(scope) ?? 0)) return;
  deadlines.set(scope, until);
  listeners.get(scope)?.forEach(listener => listener());
};

const channelFor = (scope: string): BroadcastChannel | undefined => {
  if (typeof BroadcastChannel === 'undefined') return undefined;
  let channel = channels.get(scope);
  if (channel === undefined) {
    try {
      channel = new BroadcastChannel(`openaev-stream-refusal:${scope}`);
    } catch {
      // The browser refuses the channel (blocked site data, sandboxed frame): storage and memory carry the deadline.
      return undefined;
    }
    channel.onmessage = (event: MessageEvent<{ until?: unknown } | null>) => record(scope, event.data?.until);
    channels.set(scope, channel);
  }
  return channel;
};

/** Shares a refusal: no tab of the account opens a stream before `until` (epoch ms). */
export const shareStreamRefusal = (scope: string, until: number): void => {
  const channel = channelFor(scope);
  const usable = usableDeadline(until);
  if (usable === undefined) return;
  writeStored(scope, usable);
  record(scope, usable);
  channel?.postMessage({ until: usable });
};

/** Milliseconds left before the account may open a stream again, 0 when it may now. */
export const streamRefusalWait = (scope: string): number => {
  channelFor(scope);
  const until = Math.max(deadlines.get(scope) ?? 0, readStored(scope));
  return Math.max(0, until - Date.now());
};

/** Calls back when a refusal is shared, by this tab or another one. */
export const onStreamRefusal = (scope: string, listener: RefusalListener): (() => void) => {
  channelFor(scope);
  const set = listeners.get(scope) ?? new Set<RefusalListener>();
  set.add(listener);
  listeners.set(scope, set);
  return () => {
    set.delete(listener);
  };
};

/** Forgets every deadline, stored ones included, and closes the channels. For tests: a page never calls it. */
export const resetStreamRefusals = (): void => {
  try {
    Object.keys(localStorage)
      .filter(key => key.startsWith(STORAGE_PREFIX))
      .forEach(key => localStorage.removeItem(key));
  } catch {
    // Storage is unavailable: nothing is stored.
  }
  channels.forEach(channel => channel.close());
  channels.clear();
  deadlines.clear();
  listeners.clear();
};
