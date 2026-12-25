"use client";

import { useRouter } from "next/navigation";
import { useState } from "react";
import { ErrorNote, Shell } from "@/components/Shell";
import { api, errorMessage } from "@/lib/api";
import { toLocalInput } from "@/lib/format";
import { PLACES, placeById, type Place } from "@/lib/places";
import type { NewTrip, Trip } from "@/lib/types";
import { useRetryKey } from "@/lib/useRetryKey";

const MAX_WINDOW_HOURS = 6; // the backend rejects longer windows

function defaultWindow() {
  const start = new Date();
  start.setDate(start.getDate() + 1);
  start.setHours(18, 0, 0, 0);
  const end = new Date(start.getTime() + 2 * 3600_000);
  return { from: toLocalInput(start), to: toLocalInput(end) };
}

export default function NewTripPage() {
  // The form (and its date defaults) renders only once Shell knows the user, i.e. in the browser,
  // never during prerender: the default window depends on the current time.
  return (
    <Shell title="Post a trip">
      <NewTripForm />
    </Shell>
  );
}

function NewTripForm() {
  const router = useRouter();
  const [originId, setOriginId] = useState("campus");
  const [destId, setDestId] = useState("airport");
  const [here, setHere] = useState<Place | null>(null);
  const [window_, setWindow] = useState(defaultWindow);
  const [seats, setSeats] = useState(1);
  const [bags, setBags] = useState(1);
  const [womenOnly, setWomenOnly] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const key = useRetryKey();

  const resolve = (id: string) => (id === "here" ? here : placeById(id)) ?? null;

  function useMyLocation() {
    if (!navigator.geolocation) {
      setError("Location is not available in this browser.");
      return;
    }
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        setHere({ id: "here", label: "My location", lat: pos.coords.latitude, lng: pos.coords.longitude });
        setOriginId("here");
      },
      () => setError("Couldn't get your location. Pick a pickup point from the list instead."),
      { enableHighAccuracy: true, timeout: 10000 },
    );
  }

  function validate(): string | null {
    const from = new Date(window_.from);
    const to = new Date(window_.to);
    if (originId === destId) return "Pickup and drop must be different.";
    if (!(to > from)) return "The latest departure must be after the earliest.";
    if (to.getTime() - from.getTime() > MAX_WINDOW_HOURS * 3600_000) {
      return `Keep the departure window under ${MAX_WINDOW_HOURS} hours so co-riders can plan.`;
    }
    if (from.getTime() < Date.now() - 5 * 60_000) return "The departure window must be in the future.";
    return null;
  }

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    const problem = validate();
    const origin = resolve(originId);
    const dest = resolve(destId);
    if (problem || !origin || !dest) {
      setError(problem ?? "Pick a pickup and a drop point.");
      return;
    }
    setBusy(true);
    setError(null);
    const body: NewTrip = {
      originLat: origin.lat,
      originLng: origin.lng,
      originLabel: origin.label,
      destLat: dest.lat,
      destLng: dest.lng,
      destLabel: dest.label,
      departEarliest: new Date(window_.from).toISOString(),
      departLatest: new Date(window_.to).toISOString(),
      seats,
      bags,
      womenOnly,
    };
    try {
      await api<Trip>("/trips", { method: "POST", body, idempotencyKey: key.get() });
      key.settle();
      router.push("/trips");
    } catch (err) {
      key.settle(err);
      setError(errorMessage(err));
      setBusy(false);
    }
  }

  return (
    <form onSubmit={submit} className="card flex flex-col gap-4">
      <div className="flex flex-col gap-1.5">
        <label className="text-sm font-medium" htmlFor="origin">
          Pickup
        </label>
        <select id="origin" className="field" value={originId} onChange={(e) => setOriginId(e.target.value)}>
          {here && <option value="here">My location</option>}
          {PLACES.map((p) => (
            <option key={p.id} value={p.id}>
              {p.label}
            </option>
          ))}
        </select>
        <button type="button" className="self-start text-sm text-brand hover:underline" onClick={useMyLocation}>
          Use my current location
        </button>
      </div>

      <div className="flex flex-col gap-1.5">
        <label className="text-sm font-medium" htmlFor="dest">
          Drop
        </label>
        <select id="dest" className="field" value={destId} onChange={(e) => setDestId(e.target.value)}>
          {PLACES.map((p) => (
            <option key={p.id} value={p.id}>
              {p.label}
            </option>
          ))}
        </select>
      </div>

      <fieldset className="flex flex-col gap-1.5">
        <legend className="mb-1.5 text-sm font-medium">I can leave between</legend>
        <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
          <input
            type="datetime-local"
            required
            aria-label="Earliest departure"
            className="field"
            value={window_.from}
            onChange={(e) => setWindow((w) => ({ ...w, from: e.target.value }))}
          />
          <input
            type="datetime-local"
            required
            aria-label="Latest departure"
            className="field"
            value={window_.to}
            onChange={(e) => setWindow((w) => ({ ...w, to: e.target.value }))}
          />
        </div>
        <p className="text-xs text-slate-500">A wider window means more people to match with (up to {MAX_WINDOW_HOURS} hours).</p>
      </fieldset>

      <div className="grid grid-cols-2 gap-3">
        <Stepper label="Seats" value={seats} min={1} max={4} onChange={setSeats} />
        <Stepper label="Bags" value={bags} min={0} max={6} onChange={setBags} />
      </div>

      <label className="flex items-center gap-3 text-sm">
        <input type="checkbox" className="h-4 w-4 accent-brand" checked={womenOnly} onChange={(e) => setWomenOnly(e.target.checked)} />
        Match me only with women
      </label>

      <ErrorNote message={error} />
      <button className="btn-primary" disabled={busy}>
        {busy ? "Posting…" : "Post trip"}
      </button>
    </form>
  );
}

function Stepper(props: { label: string; value: number; min: number; max: number; onChange: (n: number) => void }) {
  const { label, value, min, max, onChange } = props;
  return (
    <div className="flex flex-col gap-1.5">
      <span className="text-sm font-medium">{label}</span>
      <div className="flex items-center justify-between rounded-xl border border-slate-300 bg-white">
        <button
          type="button"
          aria-label={`Fewer ${label.toLowerCase()}`}
          className="px-4 py-2 text-lg disabled:opacity-30"
          disabled={value <= min}
          onClick={() => onChange(value - 1)}
        >
          −
        </button>
        <span className="font-semibold" aria-live="polite">
          {value}
        </span>
        <button
          type="button"
          aria-label={`More ${label.toLowerCase()}`}
          className="px-4 py-2 text-lg disabled:opacity-30"
          disabled={value >= max}
          onClick={() => onChange(value + 1)}
        >
          +
        </button>
      </div>
    </div>
  );
}
