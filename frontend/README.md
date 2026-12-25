# RidePool web app

Next.js 16 (App Router, Cache Components) + Tailwind 4. An installable PWA for riders: sign in with an email code, post a trip, get matched automatically, confirm your seat, chat with your group.

## Run

Start the backend first (see the root README), then:

```powershell
cd frontend; npm install; npm run dev
```

Open http://localhost:3000. With the backend's dev profile, sign in as `asha@demo.edu` or `ravi@demo.edu`; the one-time code is printed in the backend log.

| Env var | Default | Purpose |
|---|---|---|
| `BACKEND_URL` | `http://localhost:8080` | Where `/api/*` is proxied (server side, via `next.config.ts` rewrites) |
| `NEXT_PUBLIC_WS_URL` | `ws://localhost:8080/ws` | STOMP endpoint for live chat (the browser connects directly) |

## How it is put together

- **Same-origin API.** The browser only calls `/api/v1/...` on this origin; Next rewrites it to the backend, so there is no CORS setup and no backend URL in client code.
- **Auth** (`src/lib/api.ts`, `src/lib/auth.tsx`): access and refresh tokens in localStorage. On a 401 the client refreshes once, shared by concurrent requests because the backend rotates refresh tokens and treats reuse as theft, then retries. Trade-off: localStorage is readable by an XSS bug. React escapes all output and nothing uses `dangerouslySetInnerHTML`; an httpOnly refresh cookie is on the roadmap.
- **Idempotent actions** (`src/lib/useRetryKey.ts`): posting a trip, joining, creating and confirming send an `Idempotency-Key`. The key is reused only when the network dropped, since the server may already have acted, so a retry is safe. A new action gets a new key.
- **Background changes show up by polling** (`src/lib/usePolling.ts`): matching and deadlines run in backend workers, so pending trips and forming groups are re-fetched every few seconds while the tab is visible, and polling stops once nothing can change.
- **Chat** (`src/app/groups/[id]/Chat.tsx`): sends over REST and receives over STOMP. After every reconnect it fetches messages newer than the last one it holds, so a dropped connection loses nothing. Messages are merged by id, so one arriving both ways shows once.
- **Cache Components.** Every page renders in the browser after the session is known. `/groups/[id]` reads its param inside `<Suspense>`, which Cache Components requires for request-time params; the trip form computes its date defaults only after mount.
- **PWA.** `src/app/manifest.ts` plus icons in `public/icons` (regenerate with `scripts/make-icons.ps1`). There is no service worker yet, so there is no offline mode or web push; both are planned with notifications.

## Checks

```powershell
npm run lint; npm run build
```
