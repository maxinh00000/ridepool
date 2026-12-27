"use client";

import { useState } from "react";
import { ErrorNote } from "@/components/Shell";
import { api, errorMessage } from "@/lib/api";
import type { ReportReason, ReportResult } from "@/lib/types";

const REASONS: { value: ReportReason; label: string }[] = [
  { value: "HARASSMENT", label: "Harassment or threats" },
  { value: "UNSAFE_BEHAVIOUR", label: "Made me feel unsafe" },
  { value: "NO_SHOW", label: "Didn't show up" },
  { value: "DID_NOT_PAY", label: "Didn't pay their share" },
  { value: "FAKE_PROFILE", label: "Not who they say they are" },
  { value: "SPAM", label: "Spam or advertising" },
  { value: "OTHER", label: "Something else" },
];

type Props = {
  groupId: string;
  userId: string;
  name: string;
  blocked: boolean;
  onBlockedChange: (blocked: boolean) => void;
};

/** "Report or block" for one co-rider. Blocking is private: the other person is never told. */
export function SafetyActions({ groupId, userId, name, blocked, onBlockedChange }: Props) {
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState<ReportReason | "">("");
  const [details, setDetails] = useState("");
  const [alsoBlock, setAlsoBlock] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);

  async function toggleBlock() {
    if (!blocked && !confirm(`Block ${name}? You'll never be matched with them again. They won't be told.`)) return;
    setBusy(true);
    setError(null);
    try {
      await api(`/blocks/${userId}`, { method: blocked ? "DELETE" : "PUT" });
      onBlockedChange(!blocked);
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  async function report(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const r = await api<ReportResult>(`/groups/${groupId}/reports`, {
        method: "POST",
        body: { userId, reason, details: details.trim() || null, block: alsoBlock },
      });
      if (r.blocked) onBlockedChange(true);
      setDone(r.alreadyReported ? "You've already reported them; we're looking into it." : "Thanks. Your report was sent for review.");
      setOpen(false);
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="flex flex-col gap-2">
      <div className="flex flex-wrap gap-3 text-xs">
        {!open && !done && (
          <button type="button" className="text-slate-500 hover:text-red-700 hover:underline" onClick={() => setOpen(true)}>
            Report
          </button>
        )}
        <button type="button" className="text-slate-500 hover:text-red-700 hover:underline" disabled={busy} onClick={toggleBlock}>
          {blocked ? "Unblock" : "Block"}
        </button>
        {blocked && <span className="text-slate-500">Blocked: you won&apos;t be matched again</span>}
      </div>
      {done && <p className="text-xs text-emerald-700">{done}</p>}

      {open && (
        <form onSubmit={report} className="flex flex-col gap-3 rounded-xl border border-slate-200 bg-slate-50 p-3">
          <p className="text-sm font-medium">Report {name}</p>
          <div className="flex flex-col gap-1.5">
            <label className="text-sm" htmlFor={`reason-${userId}`}>
              What happened?
            </label>
            <select
              id={`reason-${userId}`}
              className="field"
              required
              value={reason}
              onChange={(e) => setReason(e.target.value as ReportReason)}
            >
              <option value="" disabled>
                Choose a reason
              </option>
              {REASONS.map((r) => (
                <option key={r.value} value={r.value}>
                  {r.label}
                </option>
              ))}
            </select>
          </div>
          <div className="flex flex-col gap-1.5">
            <label className="text-sm" htmlFor={`details-${userId}`}>
              Details {reason === "OTHER" ? "" : "(optional)"}
            </label>
            <textarea
              id={`details-${userId}`}
              className="field"
              rows={3}
              maxLength={1000}
              required={reason === "OTHER"}
              value={details}
              onChange={(e) => setDetails(e.target.value)}
            />
          </div>
          {!blocked && (
            <label className="flex items-start gap-2 text-sm">
              <input type="checkbox" className="mt-0.5 h-4 w-4 accent-brand" checked={alsoBlock} onChange={(e) => setAlsoBlock(e.target.checked)} />
              <span>Also block {name} so we never match you again (they won&apos;t be told)</span>
            </label>
          )}
          <p className="text-xs text-slate-500">
            Reports are reviewed by RidePool. If you&apos;re in danger, call 112. Blocking doesn&apos;t remove you from this group:
            leave it if you don&apos;t want to ride together.
          </p>
          <ErrorNote message={error} />
          <div className="flex gap-2">
            <button className="btn-danger" disabled={busy}>
              {busy ? "Sending…" : "Send report"}
            </button>
            <button type="button" className="btn-secondary" disabled={busy} onClick={() => setOpen(false)}>
              Cancel
            </button>
          </div>
        </form>
      )}
      {!open && <ErrorNote message={error} />}
    </div>
  );
}
