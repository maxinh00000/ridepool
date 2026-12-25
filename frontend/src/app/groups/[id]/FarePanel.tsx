"use client";

import Link from "next/link";
import { useState } from "react";
import { ErrorNote } from "@/components/Shell";
import { ApiError, api, errorMessage } from "@/lib/api";
import { useAuth } from "@/lib/auth";
import { formatRupees, parseRupees } from "@/lib/format";
import type { Fare } from "@/lib/types";
import { usePolling } from "@/lib/usePolling";
import { useRetryKey } from "@/lib/useRetryKey";

/**
 * LOCKED group: "I booked the cab" form. BOOKED group: who paid, everyone's share, and for each
 * rider a UPI button that opens their payments app with payee, amount and note filled in.
 * RidePool only records who owes what; the money moves in the rider's own UPI app.
 */
export function FarePanel({ groupId, status, onBooked }: { groupId: string; status: string; onBooked: () => void }) {
  if (status === "LOCKED") return <RecordFare groupId={groupId} onBooked={onBooked} />;
  if (status === "BOOKED" || status === "COMPLETED") return <FareStatus groupId={groupId} />;
  return null;
}

function RecordFare({ groupId, onBooked }: { groupId: string; onBooked: () => void }) {
  const { user } = useAuth();
  const [amount, setAmount] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const key = useRetryKey();

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    const paise = parseRupees(amount);
    if (paise === null || paise < 100) {
      setError("Enter the fare in rupees, e.g. 640 or 640.50");
      return;
    }
    if (!confirm(`Record ${formatRupees(paise)} as the total fare you paid? Everyone will be asked to pay you their share.`)) return;
    setBusy(true);
    setError(null);
    try {
      await api(`/groups/${groupId}/fare`, { method: "POST", body: { totalPaise: paise }, idempotencyKey: key.get() });
      key.settle();
      onBooked();
    } catch (err) {
      key.settle(err);
      // Someone else recorded it first: show their booking instead of an error.
      if (err instanceof ApiError && err.status === 409) onBooked();
      else setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="card flex flex-col gap-3">
      <h2 className="font-semibold">Booked the cab?</h2>
      <p className="text-sm text-slate-600">
        One of you books an Uber, Ola or auto and pays. Enter the total here and the fare is split by seats; everyone gets a
        UPI link to pay you back.
      </p>
      {!user?.upiId ? (
        <p className="rounded-xl bg-amber-50 px-3 py-2 text-sm text-amber-900">
          To be the one who pays, first{" "}
          <Link href="/profile" className="font-semibold underline">
            add your UPI ID
          </Link>{" "}
          so co-riders can pay you back.
        </p>
      ) : (
        <form onSubmit={submit} className="flex flex-col gap-2 sm:flex-row">
          <label className="sr-only" htmlFor="fare">
            Total fare in rupees
          </label>
          <div className="relative flex-1">
            <span className="pointer-events-none absolute inset-y-0 left-3 flex items-center text-slate-500">₹</span>
            <input
              id="fare"
              className="field pl-7"
              inputMode="decimal"
              placeholder="Total fare, e.g. 640"
              value={amount}
              onChange={(e) => setAmount(e.target.value)}
            />
          </div>
          <button className="btn-primary" disabled={busy || !amount.trim()}>
            {busy ? "Saving…" : "I paid this"}
          </button>
        </form>
      )}
      <ErrorNote message={error} />
    </section>
  );
}

function FareStatus({ groupId }: { groupId: string }) {
  const { user } = useAuth();
  const { data: fare, error, reload } = usePolling(
    () => api<Fare>(`/groups/${groupId}/fare`),
    5000,
    (f) => !f.settled,
  );
  const [busy, setBusy] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);
  const [editing, setEditing] = useState(false);
  const [newAmount, setNewAmount] = useState("");

  if (!fare) return error ? <ErrorNote message={error} /> : null;

  const iAmPayer = fare.payer.userId === user?.id;
  const mine = fare.shares.find((s) => s.userId === user?.id);

  async function act(id: string, call: () => Promise<unknown>) {
    setBusy(id);
    setActionError(null);
    try {
      await call();
      await reload();
    } catch (e) {
      setActionError(errorMessage(e));
    } finally {
      setBusy(null);
    }
  }

  const markPaid = (userId: string) =>
    act(`paid-${userId}`, () => api(`/groups/${groupId}/fare/shares/${userId}/paid`, { method: "POST" }));
  const markUnpaid = (userId: string) =>
    act(`unpaid-${userId}`, () => api(`/groups/${groupId}/fare/shares/${userId}/paid`, { method: "DELETE" }));

  async function correct(e: React.FormEvent) {
    e.preventDefault();
    const paise = parseRupees(newAmount);
    if (paise === null || paise < 100) {
      setActionError("Enter the fare in rupees, e.g. 640 or 640.50");
      return;
    }
    await act("correct", () => api(`/groups/${groupId}/fare`, { method: "PUT", body: { totalPaise: paise } }));
    setEditing(false);
  }

  async function copyUpi() {
    if (!fare?.payer.upiId) return;
    await navigator.clipboard.writeText(fare.payer.upiId);
    setCopied(true);
    setTimeout(() => setCopied(false), 2000);
  }

  return (
    <section className="card flex flex-col gap-4">
      <div className="flex items-start justify-between gap-3">
        <div>
          <h2 className="font-semibold">Fare</h2>
          <p className="text-sm text-slate-600">
            {iAmPayer ? "You" : fare.payer.displayName} paid {formatRupees(fare.totalPaise)} for the cab
          </p>
        </div>
        {fare.settled && (
          <span className="shrink-0 rounded-full bg-emerald-100 px-2.5 py-0.5 text-xs font-semibold text-emerald-800">All settled</span>
        )}
      </div>

      {/* The rider's own action comes first. */}
      {!iAmPayer && mine && !mine.paid && (
        <div className="flex flex-col gap-3 rounded-xl bg-brand-soft/60 p-4">
          <p className="text-sm">
            You owe <strong className="text-lg">{formatRupees(mine.amountPaise)}</strong> to {fare.payer.displayName}
          </p>
          {fare.myPayLink && (
            <a href={fare.myPayLink} className="btn-primary">
              Pay {formatRupees(mine.amountPaise)} with UPI
            </a>
          )}
          <div className="flex flex-wrap items-center gap-2 text-sm">
            <span className="text-slate-600">
              or pay to <span className="font-mono font-medium text-slate-900">{fare.payer.upiId}</span>
            </span>
            <button type="button" className="text-brand hover:underline" onClick={copyUpi}>
              {copied ? "Copied" : "Copy"}
            </button>
          </div>
          <button className="btn-secondary" disabled={busy !== null} onClick={() => markPaid(mine.userId)}>
            {busy === `paid-${mine.userId}` ? "Saving…" : "I've paid"}
          </button>
          <p className="text-xs text-slate-500">
            The UPI button opens your payments app on your phone. On a computer, pay from your phone using the UPI ID.
          </p>
        </div>
      )}
      {!iAmPayer && mine?.paid && (
        <p className="rounded-xl bg-emerald-50 px-3 py-2 text-sm text-emerald-900">
          You&apos;ve paid your share of {formatRupees(mine.amountPaise)}.
        </p>
      )}

      <ul className="divide-y divide-slate-100">
        {fare.shares.map((s) => (
          <li key={s.userId} className="flex items-center justify-between gap-3 py-2">
            <div>
              <p className="font-medium">
                {s.displayName}
                {s.userId === user?.id && <span className="text-slate-500"> (you)</span>}
              </p>
              <p className="text-sm text-slate-500">
                {formatRupees(s.amountPaise)} · {s.seats} seat{s.seats > 1 ? "s" : ""}
                {s.payer && " · paid for the cab"}
              </p>
            </div>
            <div className="flex items-center gap-2 text-sm">
              {s.payer ? null : s.paid ? (
                <>
                  <span className="text-emerald-700">Paid</span>
                  {iAmPayer && (
                    <button className="text-slate-500 hover:text-red-700" disabled={busy !== null} onClick={() => markUnpaid(s.userId)}>
                      Undo
                    </button>
                  )}
                </>
              ) : iAmPayer ? (
                <button className="btn-secondary px-3 py-1.5" disabled={busy !== null} onClick={() => markPaid(s.userId)}>
                  {busy === `paid-${s.userId}` ? "Saving…" : "Received"}
                </button>
              ) : (
                <span className="text-slate-500">Not paid yet</span>
              )}
            </div>
          </li>
        ))}
      </ul>

      {fare.canCorrect &&
        (editing ? (
          <form onSubmit={correct} className="flex flex-col gap-2 sm:flex-row">
            <div className="relative flex-1">
              <span className="pointer-events-none absolute inset-y-0 left-3 flex items-center text-slate-500">₹</span>
              <input
                className="field pl-7"
                inputMode="decimal"
                aria-label="Corrected total fare in rupees"
                placeholder="Correct total"
                value={newAmount}
                onChange={(e) => setNewAmount(e.target.value)}
              />
            </div>
            <button className="btn-primary" disabled={busy !== null}>
              Update fare
            </button>
            <button type="button" className="btn-secondary" onClick={() => setEditing(false)}>
              Cancel
            </button>
          </form>
        ) : (
          <button className="self-start text-sm text-brand hover:underline" onClick={() => setEditing(true)}>
            Typed the wrong amount? Change the fare
          </button>
        ))}
      <ErrorNote message={actionError} />
    </section>
  );
}
