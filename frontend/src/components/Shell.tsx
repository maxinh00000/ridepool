"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect } from "react";
import { api } from "@/lib/api";
import { useRequireAuth } from "@/lib/auth";
import type { User } from "@/lib/types";

const TABS = [
  { href: "/trips", label: "My trips" },
  { href: "/trips/new", label: "Post a trip" },
  { href: "/groups", label: "My groups" },
  { href: "/profile", label: "Profile" },
];

let profileRefreshed = false;

/** Signed-in page frame: top bar, bottom tab bar on phones, and the auth gate. */
export function Shell({ title, children }: { title: string; children: React.ReactNode }) {
  const { user, ready, signOut, updateUser } = useRequireAuth();
  const path = usePathname();

  // The stored profile may be stale (changed on another device, or saved by an older version):
  // refresh it from the server once per app load.
  const signedIn = ready && user !== null;
  useEffect(() => {
    if (!signedIn || profileRefreshed) return;
    profileRefreshed = true;
    api<User>("/me").then(updateUser).catch(() => {});
  }, [signedIn, updateUser]);

  if (!ready || !user) {
    return <div className="flex flex-1 items-center justify-center text-slate-500">Loading…</div>;
  }

  return (
    <div className="mx-auto flex w-full max-w-2xl flex-1 flex-col pb-20 sm:pb-6">
      <header className="sticky top-0 z-10 flex items-center justify-between border-b border-slate-200 bg-white/90 px-4 py-3 backdrop-blur">
        <Link href="/trips" className="flex items-center gap-2 font-bold text-brand">
          <span className="grid h-7 w-7 place-items-center rounded-lg bg-brand text-sm text-white">R</span>
          RidePool
        </Link>
        <nav className="hidden gap-1 sm:flex">
          {TABS.map((t) => (
            <Link
              key={t.href}
              href={t.href}
              className={`rounded-lg px-3 py-1.5 text-sm font-medium ${
                path === t.href ? "bg-brand-soft text-brand-dark" : "text-slate-600 hover:bg-slate-100"
              }`}
            >
              {t.label}
            </Link>
          ))}
        </nav>
        <button onClick={() => signOut()} className="text-sm text-slate-500 hover:text-slate-800" title={user.email}>
          Sign out
        </button>
      </header>

      <main className="flex flex-1 flex-col gap-4 px-4 py-5">
        <h1 className="text-2xl font-bold tracking-tight">{title}</h1>
        {children}
      </main>

      <nav className="fixed inset-x-0 bottom-0 z-10 grid grid-cols-4 border-t border-slate-200 bg-white sm:hidden">
        {TABS.map((t) => (
          <Link
            key={t.href}
            href={t.href}
            className={`py-3 text-center text-sm font-medium ${path === t.href ? "text-brand" : "text-slate-500"}`}
          >
            {t.label}
          </Link>
        ))}
      </nav>
    </div>
  );
}

export function ErrorNote({ message }: { message: string | null }) {
  if (!message) return null;
  return <p className="rounded-xl bg-red-50 px-3 py-2 text-sm text-red-700">{message}</p>;
}

const STATUS_STYLE: Record<string, string> = {
  PENDING: "bg-amber-100 text-amber-800",
  MATCHED: "bg-emerald-100 text-emerald-800",
  OPEN: "bg-sky-100 text-sky-800",
  FORMING: "bg-amber-100 text-amber-800",
  LOCKED: "bg-emerald-100 text-emerald-800",
  BOOKED: "bg-emerald-100 text-emerald-800",
  COMPLETED: "bg-slate-100 text-slate-600",
  EXPIRED: "bg-slate-100 text-slate-600",
  CANCELLED: "bg-slate-100 text-slate-600",
};

const STATUS_LABEL: Record<string, string> = {
  PENDING: "Looking for a match",
  MATCHED: "In a group",
  OPEN: "Open",
  FORMING: "Waiting for confirmations",
  LOCKED: "Confirmed",
  BOOKED: "Cab booked",
  COMPLETED: "Completed",
  EXPIRED: "Expired",
  CANCELLED: "Cancelled",
};

export function StatusBadge({ status }: { status: string }) {
  return (
    <span className={`shrink-0 whitespace-nowrap rounded-full px-2.5 py-0.5 text-xs font-semibold ${STATUS_STYLE[status] ?? "bg-slate-100"}`}>
      {STATUS_LABEL[status] ?? status}
    </span>
  );
}
