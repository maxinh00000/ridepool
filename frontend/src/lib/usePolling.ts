"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { errorMessage } from "./api";

/**
 * Loads data on mount and refreshes it every `intervalMs` while `shouldPoll(data)` holds and the
 * tab is visible. Matching and deadlines happen in background workers, so a pending trip's status
 * changes without any action from this page.
 */
export function usePolling<T>(load: () => Promise<T>, intervalMs: number, shouldPoll: (data: T) => boolean) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const loadRef = useRef(load);
  const pollRef = useRef(shouldPoll);
  useEffect(() => {
    loadRef.current = load;
    pollRef.current = shouldPoll;
  });

  const reload = useCallback(async () => {
    try {
      const d = await loadRef.current();
      setData(d);
      setError(null);
      return d;
    } catch (e) {
      setError(errorMessage(e));
      return null;
    }
  }, []);

  useEffect(() => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let stopped = false;
    const tick = async () => {
      const d = await reload();
      if (stopped) return;
      if (d !== null && pollRef.current(d)) {
        timer = setTimeout(() => {
          if (document.visibilityState === "visible") tick();
          else timer = setTimeout(tick, intervalMs);
        }, intervalMs);
      }
    };
    tick();
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, [reload, intervalMs]);

  return { data, error, reload };
}
