"use client";

import { Client } from "@stomp/stompjs";
import { useEffect, useRef, useState } from "react";
import { ErrorNote } from "@/components/Shell";
import { api, errorMessage, session } from "@/lib/api";
import { formatTime } from "@/lib/format";
import type { ChatMessage } from "@/lib/types";

// The socket goes straight to the backend: the Next dev server does not proxy WebSockets.
/**
 * STOMP endpoint. In production the reverse proxy serves /ws on the same origin as the page, so the
 * URL follows wherever the app is hosted. `next dev` sets NEXT_PUBLIC_WS_URL (.env.development)
 * because there the backend runs on its own port.
 */
function wsUrl(): string {
  if (process.env.NEXT_PUBLIC_WS_URL) return process.env.NEXT_PUBLIC_WS_URL;
  const scheme = window.location.protocol === "https:" ? "wss:" : "ws:";
  return `${scheme}//${window.location.host}/ws`;
}

type Status = "connecting" | "live" | "offline";

/**
 * Group chat. History and sending use REST (clear errors, works without a socket); new messages
 * arrive over STOMP on /topic/groups/{id}. After every (re)connect we fetch anything newer than the
 * last message we hold, so a dropped connection never loses messages. Messages are merged by id,
 * so one arriving both ways shows once.
 */
export function Chat({ groupId, myUserId }: { groupId: string; myUserId: string }) {
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [status, setStatus] = useState<Status>("connecting");
  const [draft, setDraft] = useState("");
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const lastIdRef = useRef<number | null>(null);
  const listRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const merge = (incoming: ChatMessage[]) =>
      setMessages((current) => {
        const byId = new Map(current.map((m) => [m.id, m]));
        incoming.forEach((m) => byId.set(m.id, m));
        const next = [...byId.values()].sort((a, b) => a.id - b.id);
        lastIdRef.current = next.length ? next[next.length - 1].id : null;
        return next;
      });

    const catchUp = async () => {
      const after = lastIdRef.current;
      const path = after === null ? `/groups/${groupId}/messages?limit=100` : `/groups/${groupId}/messages?afterId=${after}&limit=100`;
      try {
        merge(await api<ChatMessage[]>(path));
      } catch (e) {
        setError(errorMessage(e));
      }
    };

    const client = new Client({
      brokerURL: wsUrl(),
      reconnectDelay: 3000,
      heartbeatIncoming: 20000,
      heartbeatOutgoing: 20000,
      // Runs before every (re)connect: make sure the access token is fresh (api() refreshes on 401).
      beforeConnect: async () => {
        await api("/me").catch(() => {});
        client.connectHeaders = { Authorization: `Bearer ${session.access() ?? ""}` };
      },
      onConnect: () => {
        setStatus("live");
        client.subscribe(`/topic/groups/${groupId}`, (frame) => merge([JSON.parse(frame.body) as ChatMessage]));
        catchUp();
      },
      onWebSocketClose: () => setStatus("offline"),
      onStompError: () => setStatus("offline"),
    });

    catchUp();
    client.activate();
    return () => {
      client.deactivate();
    };
  }, [groupId]);

  useEffect(() => {
    // Scroll only the message list; scrollIntoView would also scroll the page to the chat.
    const list = listRef.current;
    if (list) list.scrollTo({ top: list.scrollHeight, behavior: "smooth" });
  }, [messages.length]);

  async function send(e: React.FormEvent) {
    e.preventDefault();
    const body = draft.trim();
    if (!body) return;
    setSending(true);
    setError(null);
    try {
      const sent = await api<ChatMessage>(`/groups/${groupId}/messages`, { method: "POST", body: { body } });
      setDraft("");
      setMessages((current) => (current.some((m) => m.id === sent.id) ? current : [...current, sent]));
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setSending(false);
    }
  }

  return (
    <section className="card flex flex-col gap-3">
      <div className="flex items-center justify-between">
        <h2 className="font-semibold">Chat</h2>
        <span className="flex items-center gap-1.5 text-xs text-slate-500">
          <span
            className={`h-2 w-2 rounded-full ${
              status === "live" ? "bg-emerald-500" : status === "connecting" ? "bg-amber-400" : "bg-slate-400"
            }`}
          />
          {status === "live" ? "Live" : status === "connecting" ? "Connecting…" : "Reconnecting…"}
        </span>
      </div>

      <div ref={listRef} className="flex max-h-96 min-h-32 flex-col gap-2 overflow-y-auto rounded-xl bg-slate-50 p-3" aria-live="polite">
        {messages.length === 0 && <p className="m-auto text-sm text-slate-500">No messages yet. Say hi and agree on a pickup spot.</p>}
        {messages.map((m) => {
          const mine = m.userId === myUserId;
          return (
            <div key={m.id} className={`flex max-w-[85%] flex-col ${mine ? "items-end self-end" : "items-start self-start"}`}>
              {!mine && <span className="px-1 text-xs text-slate-500">{m.displayName}</span>}
              <p
                className={`whitespace-pre-wrap break-words rounded-2xl px-3 py-2 text-sm ${
                  mine ? "bg-brand text-white" : "bg-white text-slate-900 ring-1 ring-slate-200"
                }`}
              >
                {m.body}
              </p>
              <span className="px-1 text-[11px] text-slate-400">{formatTime(m.createdAt)}</span>
            </div>
          );
        })}
      </div>

      <ErrorNote message={error} />
      <form onSubmit={send} className="flex gap-2">
        <input
          className="field"
          placeholder="Message"
          maxLength={2000}
          value={draft}
          onChange={(e) => setDraft(e.target.value)}
          aria-label="Message"
        />
        <button className="btn-primary" disabled={sending || !draft.trim()}>
          Send
        </button>
      </form>
    </section>
  );
}
