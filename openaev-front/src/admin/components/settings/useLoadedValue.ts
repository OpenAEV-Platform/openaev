import { type DependencyList, useEffect, useState } from 'react';

interface LoadedValue<T> {
  /** `null` until loaded, and after a failure. */
  value: T | null;
  failed: boolean;
}

/** A value loaded again each time `deps` change. A `null` loader loads nothing and keeps the last result. */
const useLoadedValue = <T>(load: (() => Promise<T>) | null, deps: DependencyList): LoadedValue<T> => {
  const [state, setState] = useState<LoadedValue<T>>({
    value: null,
    failed: false,
  });
  useEffect(() => {
    if (!load) return undefined;
    // The answer of an earlier load must not stand for the current value.
    let superseded = false;
    setState({
      value: null,
      failed: false,
    });
    load()
      .then((value) => {
        if (!superseded) {
          setState({
            value,
            failed: false,
          });
        }
      })
      // Already notified by the call.
      .catch(() => {
        if (!superseded) {
          setState({
            value: null,
            failed: true,
          });
        }
      });
    return () => {
      superseded = true;
    };
  }, deps);
  return state;
};

export default useLoadedValue;
