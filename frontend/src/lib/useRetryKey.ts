"use client";

import { useRef } from "react";
import { ApiError } from "./api";

function uuid(): string {
  // crypto.randomUUID needs a secure context; a phone testing over http://<LAN IP> is not one.
  if (typeof crypto.randomUUID === "function") return crypto.randomUUID();
  const b = crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

/**
 * Idempotency key for one user action. The same key is reused while attempts fail because the
 * network dropped (the server may have done the work, so a retry must not do it again); after a
 * success or a real error the next attempt is a new action and gets a new key.
 */
export function useRetryKey() {
  const ref = useRef<string | null>(null);
  return {
    get: () => (ref.current ??= uuid()),
    settle: (error?: unknown) => {
      if (!(error instanceof ApiError && error.status === 0)) ref.current = null;
    },
  };
}
