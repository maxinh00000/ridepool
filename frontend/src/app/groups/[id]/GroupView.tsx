"use client";

import { useParams, useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { ErrorNote, Shell, StatusBadge } from "@/components/Shell";
import { api, errorMessage } from "@/lib/api";
import { useAuth } from "@/lib/auth";
import { formatUntil, formatWindow } from "@/lib/format";
import type { BlockedUser, GroupDetail } from "@/lib/types";
import { usePolling } from "@/lib/usePolling";
import { useRetryKey } from "@/lib/useRetryKey";
import { Chat } from "./Chat";
import { FarePanel } from "./FarePanel";
import { SafetyActions } from "./SafetyActions";

const ACTIVE = new Set(["OPEN", "FORMING"]);

export function GroupView() {
  const { id } = useParams<{ id: string }>();
  const { user } = useAuth();
  const router = useRouter();
  const { data, error, reload } = usePolling(
    () => api<GroupDetail>(`/groups/${id}`),
    5000,
    (d) => ACTIVE.has(d.group.status),
  );
  const [busy, setBusy] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const confirmKey = useRetryKey();
  const now = useNow(30_000);
  const [blocked, setBlocked] = useState<Set<string>>(new Set());

  useEffect(() => {
    api<BlockedUser[]>("/blocks")
      .then((list) => setBlocked(new Set(list.map((b) => b.userId))))
      .catch(() => {}); // the Block links still work; they just start as "Block"
  }, []);

  function setBlockedFor(userId: string, on: boolean) {
    setBlocked((prev) => {
      const next = new Set(prev);
      if (on) next.add(userId);
      else next.delete(userId);
      return next;
    });
  }

  const me = data?.members.find((m) => m.userId === user?.id);
  const g = data?.group;

  async function confirmSeat() {
    setBusy(true);
    setActionError(null);
    try {
      await api(`/groups/${id}/confirm`, { method: "POST", idempotencyKey: confirmKey.get() });
      confirmKey.settle();
      await reload();
    } catch (e) {
      confirmKey.settle(e);
      setActionError(errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  async function leave() {
    if (!confirm("Leave this group? Your trip goes back to the matching pool.")) return;
    setBusy(true);
    setActionError(null);
    try {
      await api(`/groups/${id}/leave`, { method: "POST" });
      router.push("/trips");
    } catch (e) {
      setActionError(errorMessage(e));
      setBusy(false);
    }
  }

  return (
    <Shell title={g?.destLabel ? `Ride to ${g.destLabel}` : "Group"}>
      <ErrorNote message={error} />
      {!data && !error && <p className="text-slate-500">Loading…</p>}
      {g && data && (
        <>
          <section className="card flex flex-col gap-3">
            <div className="flex items-start justify-between gap-3">
              <div>
                <p className="text-sm text-slate-500">Leaving</p>
                <p className="font-semibold">{formatWindow(g.windowStart, g.windowEnd)}</p>
                <p className="text-sm text-slate-500">
                  {g.seatsTaken}/{g.capacity} seats taken
                </p>
              </div>
              <StatusBadge status={g.status} />
            </div>

            {g.status === "OPEN" && (
              <p className="text-sm text-slate-600">Waiting for someone going your way. We&apos;ll add matching trips automatically.</p>
            )}
            {g.status === "FORMING" && g.confirmDeadline && (
              <p className="rounded-xl bg-amber-50 px-3 py-2 text-sm text-amber-900">
                Everyone confirms by <strong>{new Date(g.confirmDeadline).toLocaleString("en-IN")}</strong> (
                {formatUntil(g.confirmDeadline, now)}). Anyone who hasn&apos;t confirmed by then is dropped.
              </p>
            )}
            {g.status === "LOCKED" && (
              <p className="rounded-xl bg-emerald-50 px-3 py-2 text-sm text-emerald-900">
                You&apos;re all set. Phone numbers are now shared below so you can coordinate the cab.
              </p>
            )}
            {g.status === "BOOKED" && (
              <p className="rounded-xl bg-emerald-50 px-3 py-2 text-sm text-emerald-900">
                The cab is booked. Settle your share below.
              </p>
            )}

            <ErrorNote message={actionError} />
            <div className="flex flex-wrap gap-2">
              {g.status === "FORMING" && me && !me.confirmed && (
                <button className="btn-primary" disabled={busy} onClick={confirmSeat}>
                  {busy ? "Confirming…" : "Confirm my seat"}
                </button>
              )}
              {ACTIVE.has(g.status) && me && (
                <button className="btn-danger" disabled={busy} onClick={leave}>
                  Leave group
                </button>
              )}
            </div>
          </section>

          <FarePanel groupId={id} status={g.status} onBooked={reload} />

          <section className="card flex flex-col gap-2">
            <h2 className="font-semibold">Riders</h2>
            <ul className="divide-y divide-slate-100">
              {data.members.map((m) => (
                <li key={m.userId} className="flex items-start justify-between gap-3 py-2">
                  <div>
                    <p className="font-medium">
                      {m.displayName}
                      {m.userId === user?.id && <span className="text-slate-500"> (you)</span>}
                    </p>
                    <p className="text-sm text-slate-500">
                      {m.seats} seat{m.seats > 1 ? "s" : ""} · {m.bags} bag{m.bags === 1 ? "" : "s"}
                    </p>
                    {m.userId !== user?.id && (
                      <SafetyActions
                        groupId={id}
                        userId={m.userId}
                        name={m.displayName}
                        blocked={blocked.has(m.userId)}
                        onBlockedChange={(on) => setBlockedFor(m.userId, on)}
                      />
                    )}
                  </div>
                  <div className="text-right text-sm">
                    {m.phone ? (
                      <a className="font-medium text-brand hover:underline" href={`tel:${m.phone}`}>
                        {m.phone}
                      </a>
                    ) : (
                      <span className={m.confirmed ? "text-emerald-700" : "text-slate-500"}>
                        {m.confirmed ? "Confirmed" : "Not confirmed"}
                      </span>
                    )}
                  </div>
                </li>
              ))}
            </ul>
          </section>

          <Chat groupId={id} myUserId={user?.id ?? ""} />
        </>
      )}
    </Shell>
  );
}

/** Current time, refreshed every `ms`, so countdowns move without refetching. */
function useNow(ms: number) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(t);
  }, [ms]);
  return now;
}
