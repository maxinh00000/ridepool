"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { ErrorNote } from "@/components/Shell";
import { api, errorMessage } from "@/lib/api";
import { useAuth } from "@/lib/auth";
import type { SignInResponse } from "@/lib/types";

export default function LoginPage() {
  const { user, ready, signIn } = useAuth();
  const router = useRouter();
  const [step, setStep] = useState<"email" | "code">("email");
  const [email, setEmail] = useState("");
  const [code, setCode] = useState("");
  const [name, setName] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);

  useEffect(() => {
    if (ready && user) router.replace("/trips");
  }, [ready, user, router]);

  async function requestCode(e?: React.FormEvent) {
    e?.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api("/auth/otp/request", { method: "POST", body: { email: email.trim() }, auth: false });
      setStep("code");
      setInfo(`We sent a 6-digit code to ${email.trim()}. It is valid for 10 minutes.`);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  async function verify(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const r = await api<SignInResponse>("/auth/otp/verify", {
        method: "POST",
        body: { email: email.trim(), code: code.trim(), displayName: name.trim() || undefined },
        auth: false,
      });
      signIn(r);
      router.replace("/trips");
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="mx-auto flex w-full max-w-sm flex-1 flex-col justify-center gap-6 px-5 py-10">
      <div className="flex flex-col items-center gap-3 text-center">
        <span className="grid h-14 w-14 place-items-center rounded-2xl bg-brand text-2xl font-bold text-white">R</span>
        <h1 className="text-3xl font-bold tracking-tight">RidePool</h1>
        <p className="text-slate-600">Share cabs with verified people from your campus and split the fare.</p>
      </div>

      {step === "email" ? (
        <form onSubmit={requestCode} className="card flex flex-col gap-3">
          <label className="text-sm font-medium" htmlFor="email">
            Your college or work email
          </label>
          <input
            id="email"
            type="email"
            required
            autoComplete="email"
            inputMode="email"
            placeholder="you@iiitb.ac.in"
            className="field"
            value={email}
            onChange={(e) => setEmail(e.target.value)}
          />
          <ErrorNote message={error} />
          <button className="btn-primary" disabled={busy}>
            {busy ? "Sending…" : "Send code"}
          </button>
          <button
            type="button"
            className="text-sm text-brand hover:underline disabled:text-slate-400 disabled:no-underline"
            disabled={!email.includes("@")}
            onClick={() => {
              // Coming back from the mail app can reload this page; let people use the code they already have.
              setInfo(`Enter the code we emailed to ${email.trim()}.`);
              setError(null);
              setStep("code");
            }}
          >
            I already have a code
          </button>
          <p className="text-xs text-slate-500">
            Only emails from domains your organisation registered can sign in. That is how everyone in a pool is verified.
          </p>
        </form>
      ) : (
        <form onSubmit={verify} className="card flex flex-col gap-3">
          {info && <p className="text-sm text-slate-600">{info}</p>}
          <label className="text-sm font-medium" htmlFor="code">
            6-digit code
          </label>
          <input
            id="code"
            required
            autoFocus
            autoComplete="one-time-code"
            inputMode="numeric"
            pattern="[0-9]{6}"
            maxLength={6}
            className="field text-center font-mono text-2xl tracking-[0.5em]"
            value={code}
            onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
          />
          <label className="text-sm font-medium" htmlFor="name">
            Name shown to co-riders <span className="font-normal text-slate-500">(first sign-in only)</span>
          </label>
          <input
            id="name"
            autoComplete="name"
            maxLength={60}
            className="field"
            value={name}
            onChange={(e) => setName(e.target.value)}
          />
          <ErrorNote message={error} />
          <button className="btn-primary" disabled={busy || code.length !== 6}>
            {busy ? "Checking…" : "Sign in"}
          </button>
          <div className="flex justify-between text-sm">
            <button type="button" className="text-slate-500 hover:text-slate-800" onClick={() => setStep("email")}>
              Change email
            </button>
            <button type="button" className="text-brand hover:underline" disabled={busy} onClick={() => requestCode()}>
              Resend code
            </button>
          </div>
        </form>
      )}
    </main>
  );
}
