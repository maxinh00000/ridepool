import type { SignInResponse } from "./types";

/**
 * Typed fetch wrapper for the RidePool API.
 *
 * - Access token (15 min) and refresh token (30 days) live in localStorage. That keeps the app
 *   simple and works offline-first as a PWA; the trade-off is that an XSS bug could read them.
 *   React escapes all rendered text and we never use dangerouslySetInnerHTML. Moving the refresh
 *   token to an httpOnly cookie is on the roadmap.
 * - On a 401 the client refreshes once (shared by concurrent requests, because the backend
 *   rotates refresh tokens and treats reuse of an old one as theft) and retries.
 * - Unsafe requests can carry an Idempotency-Key so a retry on a flaky network does not act twice.
 */

const ACCESS = "rp.access";
const REFRESH = "rp.refresh";
const USER = "rp.user";

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

export const session = {
  access: () => (typeof window === "undefined" ? null : localStorage.getItem(ACCESS)),
  refresh: () => (typeof window === "undefined" ? null : localStorage.getItem(REFRESH)),
  save(r: SignInResponse) {
    localStorage.setItem(ACCESS, r.accessToken);
    localStorage.setItem(REFRESH, r.refreshToken);
    localStorage.setItem(USER, JSON.stringify(r.user));
  },
  saveUser(user: unknown) {
    localStorage.setItem(USER, JSON.stringify(user));
  },
  user() {
    if (typeof window === "undefined") return null;
    const raw = localStorage.getItem(USER);
    return raw ? JSON.parse(raw) : null;
  },
  clear() {
    localStorage.removeItem(ACCESS);
    localStorage.removeItem(REFRESH);
    localStorage.removeItem(USER);
  },
};

let refreshing: Promise<boolean> | null = null;

async function refreshTokens(): Promise<boolean> {
  const token = session.refresh();
  if (!token) return false;
  refreshing ??= (async () => {
    try {
      const res = await fetch("/api/v1/auth/refresh", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ refreshToken: token }),
      });
      if (!res.ok) return false;
      session.save(await res.json());
      return true;
    } catch {
      return false;
    } finally {
      refreshing = null;
    }
  })();
  return refreshing;
}

type Options = { method?: string; body?: unknown; idempotencyKey?: string; auth?: boolean };

export async function api<T>(path: string, opts: Options = {}): Promise<T> {
  const { method = "GET", body, idempotencyKey, auth = true } = opts;

  const send = () => {
    const headers: Record<string, string> = { Accept: "application/json" };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (idempotencyKey) headers["Idempotency-Key"] = idempotencyKey;
    const token = auth ? session.access() : null;
    if (token) headers.Authorization = `Bearer ${token}`;
    return fetch(`/api/v1${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  };

  let res: Response;
  try {
    res = await send();
  } catch {
    throw new ApiError(0, "Can't reach the server. Check your connection and try again.");
  }
  if (res.status === 401 && auth && (await refreshTokens())) {
    res = await send();
  }
  if (res.status === 401 && auth) {
    session.clear();
    window.dispatchEvent(new Event("rp:signed-out"));
  }
  if (!res.ok) {
    let message = `Request failed (${res.status})`;
    try {
      const problem = await res.json();
      message = problem.detail ?? problem.title ?? message;
    } catch {
      // not JSON
    }
    // Suspended after signing in: the session is over, show the sign-in page (which explains why).
    if (res.status === 403 && auth && message.startsWith("Your account is suspended")) {
      session.clear();
      window.dispatchEvent(new Event("rp:signed-out"));
    }
    throw new ApiError(res.status, message);
  }
  if (res.status === 204 || res.status === 202) return undefined as T;
  const text = await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

export function errorMessage(e: unknown): string {
  return e instanceof Error ? e.message : "Something went wrong";
}
