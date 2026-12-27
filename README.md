# RidePool

[![CI](https://github.com/maxinh00000/ridepool/actions/workflows/ci.yml/badge.svg)](https://github.com/maxinh00000/ridepool/actions/workflows/ci.yml)

Multi-tenant ride-pooling SaaS for verified communities (colleges, companies, events): post a planned trip with a departure window, get grouped with people going the same way, split the fare.

- **Design doc:** [docs/DESIGN.md](docs/DESIGN.md) · **Deployment:** [docs/DEPLOY.md](docs/DEPLOY.md)
- **Backend:** Spring Boot 4.2 · Java 21 · Spring Security (JWT) · Postgres 17 + PostGIS · Redis 7 (Streams) · Flyway · WebSocket/STOMP
- **Frontend:** Next.js 16 · React 19 · Tailwind 4 · installable PWA ([frontend/README.md](frontend/README.md))

## Layout

```
backend/
  src/main/java/com/ridepool/
    auth/       email OTP sign-in, JWT access tokens, rotating refresh tokens, security config
    tenant/     tenants and their email domains
    user/       users and their profile (phone, UPI ID)
    fare/       fare split (seat-weighted, integer paise) and UPI payment links
    trip/       trip requests: entity, service, REST API
    group/      ride groups: create, suggestions, join, leave, lifecycle state machine
    chat/       group chat over REST + WebSocket (STOMP), membership-checked
    matching/   scoring, greedy grouping, partitioned matching worker (Redis Streams + leases)
    outbox/     transactional outbox + relay to Redis Streams
    common/     tenant context, idempotency keys, error mapping, clock
  src/main/resources/
    db/migration/   Flyway schema (V1 init, V2 auth/domains/groups, V3 matching/deadlines/idempotency, V4 fare split)
    db/dev/         demo tenant "demo.edu" (dev profile only)
frontend/           Next.js PWA: sign-in, trips, groups, confirm, live chat, fare and UPI payment, profile
deploy/             production: compose stack (Caddy, apps, PostGIS, Redis), Caddyfile, .env template, backups
.github/            CI (tests, multi-arch images to GHCR, SSH deploy), Dependabot
docker-compose.yml  Postgres+PostGIS (host port 5433), Redis and Mailpit (local inbox) for development
docs/DESIGN.md      system design
docs/DEPLOY.md      deployment guide: free Oracle Cloud VM, GitHub Actions secrets, operations
```

## Run locally

Prerequisites: Java 21, Maven 3.9+, Docker Desktop (running).

```powershell
docker compose up -d
```

```powershell
cd backend; mvn spring-boot:run
```

```powershell
cd frontend; npm install; npm run dev
```

Open http://localhost:3000 and sign in as `asha@demo.edu`. The code arrives in the local Mailpit inbox at http://localhost:8025 (the dev backend also prints it in its log). Sign in as `ravi@demo.edu` in a private window and post a similar trip: the matcher groups you within a second or two.

Postgres runs on host port **5433** so it does not clash with a locally installed PostgreSQL on 5432.

### Try the API (dev profile)

1. Request a code for any `@demo.edu` address. In dev, the email lands in Mailpit (http://localhost:8025) and the code is also printed in the app log (`[DEV] One-time code for ...`).

```powershell
curl.exe -X POST http://localhost:8080/api/v1/auth/otp/request -H "Content-Type: application/json" -d '{\"email\":\"asha@demo.edu\"}'
```

2. Exchange it for tokens (replace 123456 with the code from the log):

```powershell
curl.exe -X POST http://localhost:8080/api/v1/auth/otp/verify -H "Content-Type: application/json" -d '{\"email\":\"asha@demo.edu\",\"code\":\"123456\"}'
```

3. Call the API with `Authorization: Bearer <accessToken>`.

### Endpoints

| Method | Path | What it does |
|---|---|---|
| POST | `/api/v1/auth/otp/request` | Email a one-time code (domain must belong to a tenant) |
| POST | `/api/v1/auth/otp/verify` | Code → access token (15 min) + refresh token (30 days) |
| POST | `/api/v1/auth/refresh` | Rotate the refresh token; reuse of an old one revokes all sessions |
| POST | `/api/v1/auth/logout` | Revoke a refresh token |
| GET · PATCH | `/api/v1/me` | My profile / update name, phone, UPI ID (empty string clears), `emailNotifications` on/off |
| GET | `/api/v1/tenants/current` | Current tenant and its domains |
| POST | `/api/v1/admin/tenants` | Create a tenant (needs `X-Admin-Token`) |
| POST | `/api/v1/trips` · GET `/api/v1/trips/mine` · POST `/api/v1/trips/{id}/cancel` | Trips |
| POST | `/api/v1/groups` | Start a group from my trip |
| GET | `/api/v1/groups/suggestions?tripId=` | Open groups my trip fits, best match first |
| POST | `/api/v1/groups/{id}/join` · `/leave` | Join with a trip / leave |
| POST | `/api/v1/groups/{id}/confirm` | Confirm my seat; when all confirm the group locks and phones are shared |
| GET | `/api/v1/groups/mine` · `/api/v1/groups/{id}` | My groups / group detail (members only) |
| POST · PUT · GET | `/api/v1/groups/{id}/fare` | I booked the cab: record the total (LOCKED → BOOKED) / fix a typo (payer, before anyone paid) / shares, payer's UPI ID and my `upi://pay` link |
| POST · DELETE | `/api/v1/groups/{id}/fare/shares/{userId}/paid` | Mark a share paid (that rider or the payer) / undo (payer) |
| GET/POST | `/api/v1/groups/{id}/messages` | Chat history (`?afterId=` for catch-up) / send |
| GET · PUT · DELETE | `/api/v1/blocks` · `/api/v1/blocks/{userId}` | People I blocked / block someone (private; never matched together again) / unblock |
| POST | `/api/v1/groups/{id}/reports` | Report a co-rider (`userId`, `reason`, `details`, `block`); 3 different reporters suspend automatically |
| GET · POST | `/api/v1/admin/reports` · `.../{id}/dismiss` · `/api/v1/admin/users/{id}/suspend` · `/unsuspend` | Review queue (needs `X-Admin-Token`) |
| WS | `/ws` | STOMP: CONNECT with `Authorization: Bearer`, SUBSCRIBE `/topic/groups/{id}`, SEND `/app/groups/{id}/messages` |

Trips are also matched automatically: a new trip joins the best open group it fits, or forms a new group with nearby pending trips. Any authenticated `POST` accepts an `Idempotency-Key` header; a retry with the same key replays the first response. Calls are rate-limited per address, user and organization ([DESIGN.md §13.1](docs/DESIGN.md#131-rate-limiting)); a refused call gets `429` with `Retry-After`, and every response carries `RateLimit-Limit` / `RateLimit-Remaining`.

### Configuration (non-dev)

| Env var | Purpose |
|---|---|
| `JWT_SECRET` | Base64 HMAC key, at least 32 bytes (startup fails without it) |
| `OTP_PEPPER` | Secret mixed into stored code hashes (at least 16 chars) |
| `ADMIN_TOKEN` | Enables the admin tenant API; empty disables it |
| `DB_URL`, `DB_USER`, `DB_PASSWORD`, `REDIS_HOST` | Infrastructure |
| `WS_ALLOWED_ORIGINS` | Allowed WebSocket origins (the prod compose file sets `https://$DOMAIN`) |
| `MATCHING_ENABLED` | Run the matching worker on this node (default `true`); nodes share the 8 partitions through Redis leases |
| `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD` | SMTP server for sign-in codes and notifications (required outside dev; startup fails without it) |
| `MAIL_FROM` | Sender, e.g. `RidePool <no-reply@yourdomain>` |
| `MAIL_STARTTLS`, `MAIL_AUTH` | Default `true`; set `false` only for a local catcher like Mailpit |
| `APP_URL` | Public web address used in email links (the prod compose file sets `https://$DOMAIN`) |
| `NOTIFICATIONS_ENABLED` | Send match, confirmation and fare emails (default `true`) |
| `RATE_LIMIT_ENABLED` | Token-bucket rate limits in Redis (default `true`; the numbers are in `application.yml` under `ridepool.rate-limit`) |

### Email

Sign-in codes are sent over plain SMTP, so any provider works. Free tiers that cover a campus pilot:

| Provider | Free tier | Settings |
|---|---|---|
| Brevo | 300 emails/day | `MAIL_HOST=smtp-relay.brevo.com`, `MAIL_PORT=587`, SMTP login and key from the dashboard |
| Gmail | about 500/day | `MAIL_HOST=smtp.gmail.com`, `MAIL_PORT=587`, your address plus an [app password](https://myaccount.google.com/apppasswords) (needs 2-step verification) |
| Resend | 3,000/month | `MAIL_HOST=smtp.resend.com`, `MAIL_PORT=587`, `MAIL_USERNAME=resend`, API key as the password |

For good delivery to college inboxes, send from a domain you control with SPF and DKIM set up (the provider walks you through it). Use Gmail only for testing, since mail from a personal address looks like spam at scale.

**Notifications.** The same SMTP server also sends ride emails: you're matched (confirm by…), someone joined or left, the group is confirmed, your fare share, payments, and a missed deadline. They go through a database-backed queue with retries, so an SMTP outage delays them but loses none; see [DESIGN §10.2](docs/DESIGN.md#102-email-notifications). In dev they land in Mailpit at http://localhost:8025 like sign-in codes.

Sign-in codes are sent on a small background pool after the code is saved. The sign-in request returns at once, transient SMTP failures are retried with backoff, and logs show only masked addresses (`a***@demo.edu`), never codes. Printing codes to the log (`ridepool.otp.log-codes`, or the `log` sender) is refused outside the dev profile.

## Tests

```powershell
cd backend; mvn test
```

- **Unit tests:** matching engine, group state machine, trip validation, fare split math (shares always add up to the total, over 2,000 random fares) and the UPI link builder (no database).
- **`FareIntegrationTest`**: profile validation, recording the fare, the seat-weighted split, the exact `upi://pay` link, who may mark what (403), the fare frozen once someone has paid (409), undo, correction, settling, and outsiders getting 404.
- **`NotificationIntegrationTest`** (PostGIS + Redis): a whole ride narrated by email exactly once per person (matched, confirmed, booked with the right share, paid), opting out, **a redelivered event sends nothing twice**, a flaky SMTP server (the send is retried after the backoff), the missed-deadline emails to both sides, and user-typed place names escaped in HTML. `NotificationTemplatesTest` covers time zones, rupee formatting and header-injection attempts.
- **`RateLimitIntegrationTest`** (Redis): sign-in codes limited per address (no code sent once refused), one user's budget not touching another's, **a busy organization unable to starve another**, a refused trip not claiming its `Idempotency-Key`, and the chat limit refilling over time. `RateLimitUnitTest` covers IPv6 /64 grouping, config validation and **failing open when Redis is down**.
- **`SafetyIntegrationTest`** (PostGIS + Redis, matching worker on): **people who blocked each other are never matched together** by the worker, the blocker's group is hidden from suggestions and a direct join is refused without saying why, reports need a shared group and land in the admin queue once, and **three reporters suspend someone at once**: the still-valid access token is refused, the refresh token and sign-in fail, they leave the forming group and their trip is cancelled; lifting it restores sign-in.
- **`EmailOtpIntegrationTest`**: the app emails the code over SMTP to a Mailpit container; the test reads the email through Mailpit's API, signs in with the code, and checks the request did not wait for SMTP.
- **Integration tests** (`MilestoneOneIntegrationTest`, needs Docker): start a real PostGIS container with Testcontainers and cover sign-in, OTP brute-force limits, refresh-token reuse detection, tenant isolation, group create/join/leave, **6 users racing for the last seat (exactly one wins)**, and chat over REST and WebSocket.
- **`MatchingIntegrationTest`** (PostGIS + Redis containers): automatic grouping and joining, no grouping across destinations, confirm → lock → phones shared, deadline handling (drop the unconfirmed, lock or expire, rematch the confirmed), idempotent replay and 422 on a reused key, and a **chaos drill: a worker dies holding unacknowledged trip events; the survivor takes over and matches every trip exactly once**.

## CI and deployment

Every push and pull request runs the backend tests (Testcontainers) and the frontend lint and build in GitHub Actions. Pushes to `main` also build amd64 and arm64 images, push them to GHCR tagged with the commit SHA, and deploy them over SSH to a single VM running [`deploy/docker-compose.prod.yml`](deploy/docker-compose.prod.yml) behind Caddy (automatic HTTPS). Setup, operations, rollback and backups: [docs/DEPLOY.md](docs/DEPLOY.md).

Build the images locally:

```powershell
docker build -t ridepool-backend backend
docker build -t ridepool-frontend frontend
```

## Roadmap

See [docs/DESIGN.md §17](docs/DESIGN.md#17-milestones). Milestones 1 and 2, the web app, email sign-in, the fare split with UPI links, email notifications, rate limiting, block/report/suspend, CI and the deployment pipeline are done. Next: run it on a server and pilot it. Postgres row-level security is planned with the second tenant (week 7).
