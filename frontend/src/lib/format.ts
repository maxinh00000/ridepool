const day = new Intl.DateTimeFormat("en-IN", { weekday: "short", day: "numeric", month: "short" });
const time = new Intl.DateTimeFormat("en-IN", { hour: "numeric", minute: "2-digit" });

/** "Sat, 28 Dec · 6:00 pm – 8:00 pm" */
export function formatWindow(fromIso: string, toIso: string): string {
  const from = new Date(fromIso);
  const to = new Date(toIso);
  const sameDay = from.toDateString() === to.toDateString();
  return sameDay
    ? `${day.format(from)} · ${time.format(from)} – ${time.format(to)}`
    : `${day.format(from)} ${time.format(from)} – ${day.format(to)} ${time.format(to)}`;
}

export function formatTime(iso: string): string {
  return time.format(new Date(iso));
}

/** "in 3 h 20 min", or "now" once passed. */
export function formatUntil(iso: string, now: number = Date.now()): string {
  const mins = Math.round((new Date(iso).getTime() - now) / 60000);
  if (mins <= 0) return "now";
  if (mins < 60) return `in ${mins} min`;
  const h = Math.floor(mins / 60);
  const m = mins % 60;
  if (h < 48) return m ? `in ${h} h ${m} min` : `in ${h} h`;
  return `in ${Math.round(h / 24)} days`;
}

const inrWhole = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR", maximumFractionDigits: 0 });
const inrPaise = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR", minimumFractionDigits: 2 });

/** 64050 -> "₹640.50", 64000 -> "₹640", 150000 -> "₹1,500". Money is integer paise everywhere; only formatting divides. */
export function formatRupees(paise: number): string {
  return paise % 100 === 0 ? inrWhole.format(paise / 100) : inrPaise.format(paise / 100);
}

/** "640", "640.5", "640.50" -> 64050 paise; null if not a valid amount. Parsed as text, never as a float. */
export function parseRupees(input: string): number | null {
  const m = input.trim().replace(/,/g, "").match(/^(\d{1,6})(?:\.(\d{1,2}))?$/);
  if (!m) return null;
  return Number(m[1]) * 100 + Number((m[2] ?? "").padEnd(2, "0"));
}

/** Value for <input type="datetime-local"> in the user's time zone. */
export function toLocalInput(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}
