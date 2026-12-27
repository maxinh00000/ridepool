"use client";

import { useEffect, useState } from "react";
import { ErrorNote, Shell } from "@/components/Shell";
import { api, errorMessage } from "@/lib/api";
import { useAuth } from "@/lib/auth";
import type { BlockedUser, User } from "@/lib/types";

export default function ProfilePage() {
  return (
    <Shell title="Profile">
      <ProfileFormFor />
      <BlockedPeople />
    </Shell>
  );
}

/** Re-mounts the form when the profile changes on the server, so fields show the fresh values. */
function ProfileFormFor() {
  const { user } = useAuth();
  // Lives outside the keyed form: saving changes the key, which re-mounts the form.
  const [saved, setSaved] = useState(false);
  return (
    <>
      <ProfileForm key={`${user?.displayName}|${user?.phone}|${user?.upiId}|${user?.emailNotifications}`} onSaving={() => setSaved(false)} onSaved={() => setSaved(true)} />
      {saved && <p className="rounded-xl bg-emerald-50 px-3 py-2 text-sm text-emerald-800">Profile saved.</p>}
    </>
  );
}

function ProfileForm({ onSaving, onSaved }: { onSaving: () => void; onSaved: () => void }) {
  const { user, updateUser } = useAuth();
  const [name, setName] = useState(user?.displayName ?? "");
  const [phone, setPhone] = useState(user?.phone ?? "");
  const [upiId, setUpiId] = useState(user?.upiId ?? "");
  const [emails, setEmails] = useState(user?.emailNotifications ?? true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function save(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    onSaving();
    try {
      const updated = await api<User>("/me", { method: "PATCH", body: { displayName: name, phone, upiId, emailNotifications: emails } });
      onSaved();
      updateUser(updated);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <form onSubmit={save} className="card flex flex-col gap-4">
      <p className="text-sm text-slate-500">Signed in as {user?.email}</p>

      <div className="flex flex-col gap-1.5">
        <label className="text-sm font-medium" htmlFor="name">
          Name shown to co-riders
        </label>
        <input id="name" className="field" maxLength={60} required value={name} onChange={(e) => setName(e.target.value)} />
      </div>

      <div className="flex flex-col gap-1.5">
        <label className="text-sm font-medium" htmlFor="phone">
          Mobile number
        </label>
        <input
          id="phone"
          className="field"
          type="tel"
          inputMode="tel"
          autoComplete="tel"
          placeholder="+91 98000 00001"
          value={phone}
          onChange={(e) => setPhone(e.target.value)}
        />
        <p className="text-xs text-slate-500">Shared only with your co-riders once everyone in a group has confirmed.</p>
      </div>

      <div className="flex flex-col gap-1.5">
        <label className="text-sm font-medium" htmlFor="upi">
          UPI ID
        </label>
        <input
          id="upi"
          className="field"
          autoCapitalize="none"
          autoCorrect="off"
          spellCheck={false}
          placeholder="yourname@okaxis"
          value={upiId}
          onChange={(e) => setUpiId(e.target.value)}
        />
        <p className="text-xs text-slate-500">
          Needed only if you book the cab: co-riders use it to pay you back. RidePool never holds money.
        </p>
      </div>

      <label className="flex items-start gap-3" htmlFor="emails">
        <input
          id="emails"
          type="checkbox"
          className="mt-0.5 h-4 w-4 accent-brand"
          checked={emails}
          onChange={(e) => setEmails(e.target.checked)}
        />
        <span className="flex flex-col gap-0.5">
          <span className="text-sm font-medium">Email me about my rides</span>
          <span className="text-xs text-slate-500">
            When you&apos;re matched, when your group is confirmed, and when someone books the cab or pays you back.
            Sign-in codes are always sent.
          </span>
        </span>
      </label>

      <ErrorNote message={error} />
      <button className="btn-primary" disabled={busy}>
        {busy ? "Saving…" : "Save"}
      </button>
    </form>
  );
}

/** People I blocked. Only I see this list; they are never told. */
function BlockedPeople() {
  const [list, setList] = useState<BlockedUser[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api<BlockedUser[]>("/blocks").then(setList, (e) => setError(errorMessage(e)));
  }, []);

  async function unblock(b: BlockedUser) {
    setError(null);
    try {
      await api(`/blocks/${b.userId}`, { method: "DELETE" });
      setList((prev) => prev?.filter((x) => x.userId !== b.userId) ?? null);
    } catch (e) {
      setError(errorMessage(e));
    }
  }

  if (!error && (list === null || list.length === 0)) return null;
  return (
    <section className="card flex flex-col gap-2">
      <h2 className="font-semibold">Blocked people</h2>
      <p className="text-xs text-slate-500">You&apos;re never matched with them. They aren&apos;t told.</p>
      <ErrorNote message={error} />
      <ul className="divide-y divide-slate-100">
        {list?.map((b) => (
          <li key={b.userId} className="flex items-center justify-between gap-3 py-2">
            <span className="font-medium">{b.displayName}</span>
            <button className="btn-secondary" onClick={() => unblock(b)}>
              Unblock
            </button>
          </li>
        ))}
      </ul>
    </section>
  );
}
