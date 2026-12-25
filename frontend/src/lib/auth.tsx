"use client";

import { useRouter } from "next/navigation";
import { createContext, useCallback, useContext, useEffect, useSyncExternalStore } from "react";
import { api, session } from "./api";
import type { SignInResponse, User } from "./types";

type Auth = {
  user: User | null;
  ready: boolean;
  signIn: (r: SignInResponse) => void;
  updateUser: (u: User) => void;
  signOut: () => Promise<void>;
};

const AuthContext = createContext<Auth | null>(null);

// The session lives in localStorage; subscribe to changes from this tab ("rp:auth") and others ("storage").
function subscribe(onChange: () => void) {
  const events = ["storage", "rp:auth", "rp:signed-out"];
  events.forEach((e) => window.addEventListener(e, onChange));
  return () => events.forEach((e) => window.removeEventListener(e, onChange));
}

let cachedRaw: string | null = null;
let cachedUser: User | null = null;
function readUser(): User | null {
  const raw = localStorage.getItem("rp.user");
  if (raw !== cachedRaw) {
    cachedRaw = raw;
    cachedUser = raw ? (JSON.parse(raw) as User) : null;
  }
  return cachedUser;
}

const SERVER = Symbol("server");

export function AuthProvider({ children }: { children: React.ReactNode }) {
  // On the server (prerender) there is no session yet: render the "not ready" state.
  const snapshot = useSyncExternalStore<User | null | typeof SERVER>(subscribe, readUser, () => SERVER);
  const ready = snapshot !== SERVER;
  const user = snapshot === SERVER ? null : snapshot;

  const signIn = useCallback((r: SignInResponse) => {
    session.save(r);
    window.dispatchEvent(new Event("rp:auth"));
  }, []);

  const updateUser = useCallback((u: User) => {
    session.saveUser(u);
    window.dispatchEvent(new Event("rp:auth"));
  }, []);

  const signOut = useCallback(async () => {
    const refreshToken = session.refresh();
    if (refreshToken) {
      await api("/auth/logout", { method: "POST", body: { refreshToken }, auth: false }).catch(() => {});
    }
    session.clear();
    window.dispatchEvent(new Event("rp:auth"));
  }, []);

  return <AuthContext.Provider value={{ user, ready, signIn, updateUser, signOut }}>{children}</AuthContext.Provider>;
}

export function useAuth(): Auth {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error("useAuth outside AuthProvider");
  return ctx;
}

/** For signed-in pages: sends visitors without a session to /login. */
export function useRequireAuth(): Auth {
  const auth = useAuth();
  const router = useRouter();
  useEffect(() => {
    if (auth.ready && !auth.user) router.replace("/login");
  }, [auth.ready, auth.user, router]);
  return auth;
}
