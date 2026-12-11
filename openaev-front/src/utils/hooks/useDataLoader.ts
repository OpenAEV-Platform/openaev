import { normalize, schema } from 'normalizr';
import { type DependencyList, useEffect } from 'react';

import { DATA_DELETE_SUCCESS } from '../../constants/ActionTypes';
import { store } from '../../store';
import { buildUri } from '../Action';
import { ingestBulkOperation } from '../bulkOperations';
import { openSharedStream, type StreamConnection } from '../sse/SharedEventSource';
import { type NormalizedSsePayload, SseActionBatcher } from '../sse/SseActionBatcher';
import { isStreamRefused, notifyTooManyStreams, REFUSED_STREAM_DELAY } from '../sse/streamRefusal';
import { shareStreamRefusal, streamRefusalWait } from '../sse/streamRefusalDeadline';
import { evaluateWatchdogTick } from '../sse/watchdogPolicy';

const EVENT_TRY_DELAY = 1500;
const EVENT_PING_MAX_TIME = 5000;

const ERROR_30S_MAX_TIME = 30000;
const ERROR_5M_MAX_TIME = 300000;
const ERROR_2S_DELAY = 2000;
const ERROR_10S_DELAY = 10000;
const ERROR_30S_DELAY = 30000;

type Loader = () => unknown;
type StreamHandler = (event: MessageEvent) => void;

interface StreamEntityEvent {
  listened?: boolean;
  attribute_schema?: string;
  attribute_id?: string;
  event_type: string;
  instance: Record<string, unknown>;
}

// pristine is used to avoid duplicate requests at the launch of the app
let pristine = true;
// Whether the mounted screens have loaded since they mounted (by an open stream or by a refusal):
// the refusal load runs once per mount, whatever the stream showed before the screens left.
let loadedSinceMount = false;
let sseClient: StreamConnection | undefined;
let lastPingDate = new Date().getTime();
let lastWatchdogTickAt = new Date().getTime();
let reconnectTimeoutId: ReturnType<typeof setTimeout> | undefined;
// The account whose refusal notice the tab shows: one notice until a stream opens, or until every
// screen leaves after the deadline.
let refusalNotifiedScope: string | undefined;
// The request that asks whether the platform refuses the stream, aborted when the tab leaves.
let probeController: AbortController | undefined;
const listeners = new Set<Loader>();
// Feature-scoped subscribers to named stream event types, keyed by type. Kept at module level
// alongside the single EventSource so they survive — and are re-attached to — every reconnection.
const streamEventSubscribers = new Map<string, Set<StreamHandler>>();
// One stable listener per type, so a type is attached at most once per connection (attaching per
// subscriber would deliver an event twice to a type that already had one). It reads the subscriber
// set at event time rather than closing over it, so subscribing and unsubscribing mid-connection
// take effect immediately.
const streamEventDispatchers = new Map<string, StreamHandler>();
const dispatcherFor = (type: string): StreamHandler => {
  let dispatcher = streamEventDispatchers.get(type);
  if (dispatcher === undefined) {
    dispatcher = (event: MessageEvent) => {
      streamEventSubscribers.get(type)?.forEach((handler) => {
        try {
          handler(event);
        } catch {
          // A subscriber must never break the SSE processing of this tab.
        }
      });
    };
    streamEventDispatchers.set(type, dispatcher);
  }
  return dispatcher;
};

const SSE_BATCH_INTERVAL = 200;
const IDLE_CALLBACK_TIMEOUT = 1000;
// Coalesced per-entity backlog of SSE events awaiting dispatch. Bounded by the
// number of distinct entities touched (last snapshot wins), never by raw event
// volume - critical for background tabs where flush timers are throttled but
// SSE network events keep arriving for many minutes.
const batcher = new SseActionBatcher();
// Set when the backlog overflowed (typically during a long background period):
// the buffered events were dropped and a full reload of every registered
// loader replaces them as soon as the tab is visible again.
let needsResync = false;
let batchTimeoutId: ReturnType<typeof setTimeout> | undefined;
let idleCallbackId: number | undefined;
let autoReConnectIntervalId: ReturnType<typeof setInterval> | undefined;

const drainPendingActions = () => {
  batcher.drain().forEach(action => store.dispatch(action));
};

const reloadAllListeners = () => {
  [...listeners].forEach(load => load());
};

const flushPendingActions = () => {
  batchTimeoutId = undefined;
  if (batcher.size === 0) return;
  if (typeof requestIdleCallback !== 'function') {
    drainPendingActions();
    return;
  }
  // Keep a single idle callback in flight at a time. It drains whatever is
  // queued when it actually runs, so later 200ms batches never schedule extra
  // idle callbacks that we cannot track/cancel (which could otherwise dispatch
  // after the last listener unmounts).
  if (idleCallbackId !== undefined) return;
  idleCallbackId = requestIdleCallback(() => {
    idleCallbackId = undefined;
    drainPendingActions();
  }, { timeout: IDLE_CALLBACK_TIMEOUT });
};

const scheduleBatchedDispatch = () => {
  // Timer handles are compared against undefined (not truthiness) since a valid
  // handle can be 0 in some implementations/polyfills.
  if (batchTimeoutId === undefined) {
    batchTimeoutId = setTimeout(flushPendingActions, SSE_BATCH_INTERVAL);
  }
};

const cancelScheduledFlush = () => {
  if (batchTimeoutId !== undefined) {
    clearTimeout(batchTimeoutId);
    batchTimeoutId = undefined;
  }
  // requestIdleCallback can return 0 in some polyfills, so compare against
  // undefined explicitly (matching flushPendingActions) rather than a truthy
  // check that would skip cancellation for a 0 handle.
  if (idleCallbackId !== undefined && typeof cancelIdleCallback === 'function') {
    cancelIdleCallback(idleCallbackId);
    idleCallbackId = undefined;
  }
};

const cancelPendingBatches = () => {
  cancelScheduledFlush();
  batcher.clear();
};

// Drop the (now stale) backlog and refetch everything the mounted components
// need. Used when the coalesced backlog overflowed its cap: replaying that
// much history through the store is slower than a fresh API load.
const resyncNow = () => {
  needsResync = false;
  cancelPendingBatches();
  reloadAllListeners();
};

const isDocumentHidden = () => typeof document !== 'undefined' && document.visibilityState === 'hidden';

// No stream will open for a while (the platform refuses it): the first time, the mounted screens
// load what they need, and the screens mounted later load on their own, as after an open stream.
// This runs once for as long as screens stay mounted (the retries of the connection do not reload);
// when every screen has left, the next mount starts again. A later open reloads everything again.
const loadWithoutStream = () => {
  if (loadedSinceMount) return;
  loadedSinceMount = true;
  pristine = false;
  cancelPendingBatches();
  if (isDocumentHidden()) {
    needsResync = true;
    return;
  }
  needsResync = false;
  reloadAllListeners();
};

// The platform refuses the stream of the account: the screens load without one, and the tab shows
// one notice.
const handleRefusal = (scope: string) => {
  loadWithoutStream();
  if (refusalNotifiedScope === scope) return;
  refusalNotifiedScope = scope;
  try {
    notifyTooManyStreams();
  } catch {
    // A notice that fails to show does not stop the load or the reconnect.
  }
};

// Flush (or resync) as soon as the tab becomes visible again: the throttled
// timers may not have drained the backlog for many minutes, and doing it right
// on the visibility transition keeps the refocused page snappy. Also reset the
// ping clock so the watchdog never mistakes the background period for a dead
// connection (which would close/reopen the EventSource and refetch every
// mounted loader on every tab switch).
const handleVisibilityChange = () => {
  if (isDocumentHidden()) return;
  if (listeners.size === 0) return;
  lastPingDate = new Date().getTime();
  if (needsResync) {
    resyncNow();
  } else if (batcher.size > 0) {
    cancelScheduledFlush();
    drainPendingActions();
  }
};

if (typeof document !== 'undefined') {
  document.addEventListener('visibilitychange', handleVisibilityChange);
}

// Scopes the shared stream to the logged user: the server authorizes its events for that user.
const currentUserScope = (): string => {
  // 'logged' holds a plain object once logged in, an empty Immutable map before.
  const { app } = store.getState() as { app?: { get: (key: 'logged') => { user?: string } | null | undefined } };
  return app?.get('logged')?.user ?? 'anonymous';
};

const useDataLoader = (loader: Loader = () => {}, refetchArg: DependencyList = []) => {
  const sseConnect = (): StreamConnection | undefined => {
    // Bail out where EventSource is unavailable (jsdom/tests, older browsers)
    // so reconnect timers/intervals can never throw on `new EventSource(...)`.
    if (typeof EventSource === 'undefined') {
      return undefined;
    }
    if (reconnectTimeoutId !== undefined) {
      clearTimeout(reconnectTimeoutId);
      reconnectTimeoutId = undefined;
    }
    if (autoReConnectIntervalId !== undefined) {
      clearInterval(autoReConnectIntervalId);
      autoReConnectIntervalId = undefined;
    }
    // Reset the ping clock for the fresh connection. Otherwise a stale
    // lastPingDate (e.g. after all listeners unmounted for a while and later
    // remounted) would make the autoReConnect check fire immediately and loop
    // before the first ping of the new connection arrives.
    lastPingDate = new Date().getTime();
    lastWatchdogTickAt = new Date().getTime();
    const scope = currentUserScope();
    const client = openSharedStream(buildUri('/api/stream'), scope);
    sseClient = client;
    let opened = false;
    autoReConnectIntervalId = setInterval(() => {
      if (listeners.size === 0) {
        clearInterval(autoReConnectIntervalId);
        autoReConnectIntervalId = undefined;
        return;
      }
      const current = new Date().getTime();
      const decision = evaluateWatchdogTick({
        now: current,
        lastPingDate,
        lastTickAt: lastWatchdogTickAt,
        hidden: isDocumentHidden(),
        tickInterval: EVENT_TRY_DELAY,
        pingMaxTime: EVENT_PING_MAX_TIME,
      });
      lastWatchdogTickAt = current;
      if (decision === 'reset-ping-clock') {
        lastPingDate = current;
      } else if (decision === 'reconnect') {
        clearInterval(autoReConnectIntervalId);
        autoReConnectIntervalId = undefined;
        sseClient?.close();
        sseConnect();
      }
    }, EVENT_TRY_DELAY);
    client.addEventListener('open', () => {
      opened = true;
      refusalNotifiedScope = undefined;
      pristine = false;
      loadedSinceMount = true;
      // The full reload supersedes anything still buffered (or dropped) from the previous connection.
      cancelPendingBatches();
      if (isDocumentHidden()) {
        // Hidden tab: defer the reload to the visibility transition, so background tabs never hammer
        // the API (every tab gets this event when the shared stream changes hands).
        needsResync = true;
        return;
      }
      needsResync = false;
      reloadAllListeners();
    });
    client.addEventListener('message', (event) => {
      // Once a full resync is pending (the backlog overflowed while the tab
      // was hidden), individual events are stale: skip even the parse work.
      if (needsResync) return;
      const data = JSON.parse(event.data) as StreamEntityEvent;
      if (data.listened) {
        // A malformed event (missing schema/id - e.g. a backend entity whose @Id
        // lives deeper in its class hierarchy than the event builder inspects)
        // must never throw out of the SSE handler: it would flood the console
        // with uncaught errors, one per mutation, while a running simulation
        // streams. Skip it - the initial fetch and later reloads reconcile.
        if (!data.attribute_schema || !data.attribute_id) {
          // eslint-disable-next-line no-console
          console.warn('[SSE] Skipping malformed stream event (missing schema or id attribute)', data);
          return;
        }
        const entityId = data.instance[data.attribute_id] as string;
        if (data.event_type === DATA_DELETE_SUCCESS) {
          batcher.addDelete(data.attribute_schema, entityId);
        } else {
          const schemaInfo = { idAttribute: data.attribute_id };
          const schemas = new schema.Entity(
            data.attribute_schema,
            {},
            schemaInfo,
          );
          const dataNormalize = normalize(data.instance, schemas) as NormalizedSsePayload;
          batcher.addUpsert(data.event_type, data.attribute_schema, entityId, dataNormalize);
        }
        if (batcher.isOverCap()) {
          cancelPendingBatches();
          needsResync = true;
          if (!isDocumentHidden()) {
            // Overflow while visible (extreme burst): resync immediately.
            // While hidden, the resync waits for the visibility transition so
            // a background tab never hammers the API.
            resyncNow();
          }
          return;
        }
        scheduleBatchedDispatch();
      }
    });
    // Massive operations do not stream one event per mutated entity (which used to force a
    // refresh per delete on every open screen): they emit aggregated progress snapshots instead.
    // The header indicator renders them live, and the data of mounted screens is refreshed
    // exactly once, when an operation reaches a terminal state.
    client.addEventListener('bulk-operation', (event) => {
      // A malformed payload must never break the SSE processing of this tab: skip it, the
      // periodic seed endpoint reconciles the indicator anyway.
      let justFinished: boolean;
      try {
        justFinished = ingestBulkOperation(JSON.parse(event.data));
      } catch {
        return;
      }
      if (justFinished) {
        if (isDocumentHidden()) {
          // Hidden tab: defer the reload to the visibility transition, like the
          // backlog-overflow resync, so background tabs never hammer the API.
          needsResync = true;
        } else {
          resyncNow();
        }
      }
    });
    // Feature-scoped stream events (see subscribeStreamEvent): one dispatcher per type, re-attached
    // to every new connection, so a subscriber never has to know the connection was recycled.
    streamEventSubscribers.forEach((handlers, type) => {
      client.addEventListener(type, dispatcherFor(type));
    });
    // The platform refused the stream of the account: this tab opens none before the shared deadline.
    client.addEventListener('refused', () => handleRefusal(scope));
    client.addEventListener('ping', () => {
      lastPingDate = new Date().getTime();
    });
    // A connection attempt started (the shared stream changing hands or opening this tab's own): give it
    // the full ping budget before the watchdog judges it dead.
    client.addEventListener('connecting', () => {
      lastPingDate = new Date().getTime();
    });
    client.onerror = () => {
      // Only the leader asks, and only for a stream that never opened.
      const mayBeRefused = !opened && client.isLeader?.() !== false;
      clearInterval(autoReConnectIntervalId);
      autoReConnectIntervalId = undefined;
      client.close();
      const reconnectAfter = (delay: number) => {
        reconnectTimeoutId = setTimeout(sseConnect, delay);
      };
      const timeFromLastPingDate = new Date().getTime() - lastPingDate;
      let delay = ERROR_30S_DELAY;
      if (timeFromLastPingDate < ERROR_30S_MAX_TIME) {
        delay = ERROR_2S_DELAY;
      } else if (timeFromLastPingDate < ERROR_5M_MAX_TIME) {
        delay = ERROR_10S_DELAY;
      }
      if (!mayBeRefused) {
        reconnectAfter(delay);
        return;
      }
      probeController?.abort();
      const probe = new AbortController();
      probeController = probe;
      isStreamRefused(buildUri('/api/stream'), probe.signal)
        .then((refused) => {
          // The tab left or reconnected meanwhile: nothing to schedule.
          if (sseClient !== client) return;
          if (refused) {
            delay = REFUSED_STREAM_DELAY;
            // Every tab of the account waits for the same deadline, and loads without a stream.
            shareStreamRefusal(scope, Date.now() + REFUSED_STREAM_DELAY);
            handleRefusal(scope);
          }
        })
        // A notice that fails to show does not stop the reconnect.
        .catch(() => {})
        .then(() => {
          if (sseClient === client) reconnectAfter(delay);
        });
    };
    return client;
  };
  useEffect(() => {
    listeners.add(loader);
    if (typeof EventSource !== 'undefined' && sseClient === undefined) {
      sseClient = sseConnect();
    } else if (!pristine) {
      const load = async () => {
        await loader();
      };
      load();
    }
    return () => {
      listeners.delete(loader);
      if (listeners.size === 0) {
        if (reconnectTimeoutId !== undefined) {
          clearTimeout(reconnectTimeoutId);
          reconnectTimeoutId = undefined;
        }
        if (autoReConnectIntervalId !== undefined) {
          clearInterval(autoReConnectIntervalId);
          autoReConnectIntervalId = undefined;
        }
        probeController?.abort();
        probeController = undefined;
        loadedSinceMount = false;
        // The next mount connects anew: during a cooldown it loads without a stream, once, and shows
        // no second notice; after the deadline a new refusal shows its own.
        if (streamRefusalWait(currentUserScope()) > 0) {
          pristine = true;
        } else {
          refusalNotifiedScope = undefined;
        }
        cancelPendingBatches();
        needsResync = false;
        sseClient?.close();
        sseClient = undefined;
      }
    };
  }, refetchArg);
};

/**
 * Subscribes to a named event type on the shared platform stream and returns its unsubscribe.
 *
 * A feature that only needs a "something changed, refetch" nudge uses this instead of opening its
 * own connection: the handler is attached to the current EventSource and re-attached to every later
 * one, so reconnections are invisible to the caller. Handlers are per-type and isolated — one that
 * throws never breaks the tab's SSE processing.
 */
export const subscribeStreamEvent = (type: string, handler: StreamHandler): (() => void) => {
  const handlers = streamEventSubscribers.get(type) ?? new Set<StreamHandler>();
  const isFirstOfType = handlers.size === 0;
  handlers.add(handler);
  streamEventSubscribers.set(type, handlers);
  if (sseClient !== undefined && isFirstOfType) {
    // Live connection, first subscriber of this type: attach the dispatcher once. Later subscribers
    // ride the same one, and the reconnect path attaches it to every subsequent connection.
    sseClient.addEventListener(type, dispatcherFor(type));
  }
  return () => {
    handlers.delete(handler);
    // The dispatcher stays attached: it is a no-op with no subscribers, and keeping it means the next
    // subscriber of this type is reached on the current connection without re-attaching.
  };
};

/**
 * Whether the shared stream is currently delivering: the server pings every second, so a ping older
 * than the watchdog threshold means the connection is effectively down. Callers that treat the
 * stream as a nudge use this to decide how hard they must poll as a safety net; an environment with
 * no EventSource at all is never healthy. Neither is a tab whose account waits for a refusal deadline:
 * it opens no stream before it, and the connection signals it sends serve the watchdog only.
 */
export const isStreamHealthy = (): boolean => {
  if (typeof EventSource === 'undefined' || sseClient === undefined) {
    return false;
  }
  if (streamRefusalWait(currentUserScope()) > 0) {
    return false;
  }
  return new Date().getTime() - lastPingDate < EVENT_PING_MAX_TIME;
};

export default useDataLoader;
