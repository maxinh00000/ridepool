"use client";

import Link from "next/link";
import { ErrorNote, Shell, StatusBadge } from "@/components/Shell";
import { api } from "@/lib/api";
import { formatUntil, formatWindow } from "@/lib/format";
import type { GroupSummary } from "@/lib/types";
import { usePolling } from "@/lib/usePolling";

export default function GroupsPage() {
  const { data: groups, error } = usePolling(
    () => api<GroupSummary[]>("/groups/mine"),
    8000,
    (gs) => gs.some((g) => g.status === "OPEN" || g.status === "FORMING"),
  );

  return (
    <Shell title="My groups">
      <ErrorNote message={error} />
      {groups === null && !error && <p className="text-slate-500">Loading…</p>}
      {groups?.length === 0 && (
        <p className="card text-slate-600">
          You&apos;re not in any group yet. Post a trip and we&apos;ll group you automatically.
        </p>
      )}
      {groups?.map((g) => (
        <Link key={g.id} href={`/groups/${g.id}`} className="card flex items-start justify-between gap-3 hover:border-brand">
          <div>
            <p className="font-semibold">{g.destLabel ?? "Group"}</p>
            <p className="text-sm text-slate-600">{formatWindow(g.windowStart, g.windowEnd)}</p>
            <p className="text-sm text-slate-500">
              {g.seatsTaken}/{g.capacity} seats
              {g.status === "FORMING" && g.confirmDeadline && ` · confirm ${formatUntil(g.confirmDeadline)}`}
            </p>
          </div>
          <StatusBadge status={g.status} />
        </Link>
      ))}
    </Shell>
  );
}
