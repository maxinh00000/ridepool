"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { ErrorNote, Shell, StatusBadge } from "@/components/Shell";
import { api, errorMessage } from "@/lib/api";
import { formatWindow } from "@/lib/format";
import type { GroupDetail, GroupSummary, Trip } from "@/lib/types";
import { usePolling } from "@/lib/usePolling";
import { useRetryKey } from "@/lib/useRetryKey";

export default function TripsPage() {
  const { data: trips, error, reload } = usePolling(
    () => api<Trip[]>("/trips/mine"),
    4000,
    (ts) => ts.some((t) => t.status === "PENDING"),
  );

  const upcoming = trips?.filter((t) => t.status === "PENDING" || t.status === "MATCHED") ?? [];
  const past = trips?.filter((t) => t.status === "CANCELLED" || t.status === "EXPIRED") ?? [];

  return (
    <Shell title="My trips">
      <ErrorNote message={error} />
      {trips === null && !error && <p className="text-slate-500">Loading…</p>}
      {trips !== null && upcoming.length === 0 && (
        <div className="card flex flex-col items-start gap-3">
          <p className="text-slate-700">No upcoming trips. Post one and we&apos;ll find people going the same way.</p>
          <Link href="/trips/new" className="btn-primary">
            Post a trip
          </Link>
        </div>
      )}
      {upcoming.map((t) => (
        <TripCard key={t.id} trip={t} onChange={reload} />
      ))}
      {past.length > 0 && (
        <details className="mt-2">
          <summary className="cursor-pointer text-sm font-medium text-slate-500">Past and cancelled ({past.length})</summary>
          <div className="mt-3 flex flex-col gap-3 opacity-70">
            {past.map((t) => (
              <TripCard key={t.id} trip={t} onChange={reload} />
            ))}
          </div>
        </details>
      )}
    </Shell>
  );
}

function TripCard({ trip, onChange }: { trip: Trip; onChange: () => void }) {
  const [showSuggestions, setShowSuggestions] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function cancel() {
    if (!confirm("Cancel this trip?")) return;
    setBusy(true);
    try {
      await api(`/trips/${trip.id}/cancel`, { method: "POST" });
      onChange();
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <article className="card flex flex-col gap-3">
      <div className="flex items-start justify-between gap-3">
        <div>
          <p className="font-semibold">
            {trip.originLabel ?? "Pickup"} → {trip.destLabel ?? "Drop"}
          </p>
          <p className="text-sm text-slate-600">{formatWindow(trip.departEarliest, trip.departLatest)}</p>
          <p className="text-sm text-slate-500">
            {trip.seats} seat{trip.seats > 1 ? "s" : ""} · {trip.bags} bag{trip.bags === 1 ? "" : "s"}
            {trip.womenOnly && " · women only"}
          </p>
        </div>
        <StatusBadge status={trip.status} />
      </div>

      {trip.status === "PENDING" && (
        <p className="text-sm text-slate-600">
          We&apos;re matching you automatically with people going the same way. You can also pick a group yourself.
        </p>
      )}
      <ErrorNote message={error} />

      <div className="flex flex-wrap gap-2">
        {trip.status === "MATCHED" && trip.groupId && (
          <Link href={`/groups/${trip.groupId}`} className="btn-primary">
            Open group
          </Link>
        )}
        {trip.status === "PENDING" && (
          <>
            <button className="btn-secondary" onClick={() => setShowSuggestions((s) => !s)}>
              {showSuggestions ? "Hide groups" : "Browse groups"}
            </button>
            <button className="btn-danger" disabled={busy} onClick={cancel}>
              Cancel trip
            </button>
          </>
        )}
      </div>

      {showSuggestions && trip.status === "PENDING" && <Suggestions trip={trip} />}
    </article>
  );
}

function Suggestions({ trip }: { trip: Trip }) {
  const router = useRouter();
  const { data: groups, error } = usePolling(
    () => api<GroupSummary[]>(`/groups/suggestions?tripId=${trip.id}`),
    10000,
    () => true,
  );
  const [busy, setBusy] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const joinKey = useRetryKey();
  const createKey = useRetryKey();

  async function join(groupId: string) {
    setBusy(groupId);
    setActionError(null);
    try {
      await api<GroupDetail>(`/groups/${groupId}/join`, {
        method: "POST",
        body: { tripId: trip.id },
        idempotencyKey: joinKey.get(),
      });
      joinKey.settle();
      router.push(`/groups/${groupId}`);
    } catch (e) {
      joinKey.settle(e);
      setActionError(errorMessage(e));
      setBusy(null);
    }
  }

  async function startGroup() {
    setBusy("new");
    setActionError(null);
    try {
      const g = await api<GroupDetail>("/groups", {
        method: "POST",
        body: { tripId: trip.id },
        idempotencyKey: createKey.get(),
      });
      createKey.settle();
      router.push(`/groups/${g.group.id}`);
    } catch (e) {
      createKey.settle(e);
      setActionError(errorMessage(e));
      setBusy(null);
    }
  }

  return (
    <div className="flex flex-col gap-2 rounded-xl bg-slate-50 p-3">
      <ErrorNote message={error ?? actionError} />
      {groups === null && !error && <p className="text-sm text-slate-500">Finding groups…</p>}
      {groups?.length === 0 && <p className="text-sm text-slate-600">No open groups fit this trip yet.</p>}
      {groups?.map((g) => (
        <div key={g.id} className="flex items-center justify-between gap-3 rounded-lg bg-white p-3 ring-1 ring-slate-200">
          <div className="text-sm">
            <p className="font-medium">{g.destLabel ?? "Group"}</p>
            <p className="text-slate-600">{formatWindow(g.windowStart, g.windowEnd)}</p>
            <p className="text-slate-500">
              {g.seatsTaken}/{g.capacity} seats taken
              {g.matchScore !== null && ` · ${Math.round(g.matchScore * 100)}% match`}
            </p>
          </div>
          <button className="btn-primary" disabled={busy !== null} onClick={() => join(g.id)}>
            {busy === g.id ? "Joining…" : "Join"}
          </button>
        </div>
      ))}
      <button className="btn-secondary self-start" disabled={busy !== null} onClick={startGroup}>
        {busy === "new" ? "Starting…" : "Start my own group"}
      </button>
    </div>
  );
}
