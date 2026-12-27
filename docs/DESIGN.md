# RidePool — System Design

> Working name. A multi-tenant SaaS that lets verified members of a community (a college, a company, an event) pool pre-planned rides: post a trip with a time window, get grouped with people going the same way, and split the fare.

Status: v0.3, milestones 1–2 implemented · Owner: you · Last updated: 2026-12-25

---

## 1. Problem

Before every holiday, long weekend and semester end, hundreds of students leave campus for the same few places (airport, railway station, bus stand) within the same few hours. Today they coordinate through WhatsApp groups:

- Messages get buried; people end up travelling alone and paying 3–4× more.
- There is no verification: anyone in a forwarded group can join.
- Splitting the fare and chasing payments is awkward.

Uber/Ola pooling does not solve this: it matches strangers on demand within minutes, has low match rates, and has been repeatedly paused. Our users know days in advance when they leave, and they trust people from their own community.

## 2. Goals and non-goals

**Goals**
1. Verified-community pooling: only users with an allowed email domain can join a tenant.
2. Pre-planned matching on route + time window + luggage + preferences.
3. Group lifecycle with confirmation deadlines and automatic waitlist refill.
4. Real-time group chat and status updates.
5. Fair fare split, settled through UPI links.
6. Multi-tenant SaaS: self-serve onboarding, per-tenant config, admin analytics, plan limits.

**Non-goals (v1)**
- We do not run vehicles, employ drivers or dispatch cabs. Booking happens in Uber/Ola/any taxi through deep links.
- We do not hold or move money (no payment-aggregator licence needed).
- No live GPS tracking of the ride (v2: share-trip link).

## 3. Users and tenants

| Role | Can do |
|---|---|
| Member | Post trips, join/leave groups, chat, confirm, split fare, rate |
| Tenant admin | Configure domains, preset places, rules (women-only option, group size), see analytics |
| Platform admin (us) | Manage tenants, plans, abuse reports, global metrics |

A **tenant** is an organization: `IIIT Bangalore`, `Acme Corp Bengaluru`, `Infin8 2027`. Users belong to exactly one tenant, determined by their verified email domain.

## 4. Core user flow

1. Sign in with work/college email → OTP → JWT.
2. Post a trip: origin (preset or map pin), destination, `departure window [earliest, latest]`, bags, seats, preferences.
3. Matching assigns the request to a group (instantly if possible, otherwise in the next batch run).
4. Members get notified, see each other's first names and chat.
5. Each member confirms before `confirm_deadline`. Unconfirmed members are released; waitlisted requests fill the spot.
6. Group becomes `LOCKED`; phone numbers are revealed; one member books the cab via deep link.
7. After the ride: enter actual fare → split computed → UPI links → mark paid → rate.

## 5. Capacity estimates

Per campus of ~5,000 students:

- Normal week: ~50–200 trip requests/day.
- Holiday spike: ~2,000 requests within ~6 hours → ~0.1 req/s average, bursts of 20–50 req/s when a notification goes out.
- Chat: ~10 messages per group, ~500 groups at peak → trivial for one node.

Target design point for load tests: **50 tenants, 10k requests in 10 minutes, p99 time-to-match < 2 s, API p99 < 200 ms.** The system is not throughput-bound; the interesting problems are **correctness under concurrency** (no person in two groups), **matching quality**, and **reliable state transitions and notifications**.

## 6. Architecture

```
 Next.js PWA
     │ REST (JSON)           WebSocket (STOMP)
     ▼                            ▼
┌───────────────────────────────────────────┐
│ Spring Boot app (stateless, N replicas)   │
│  ├─ auth / tenants / users                │
│  ├─ trips / groups (state machine)        │
│  ├─ chat + realtime gateway               │
│  ├─ matching workers  ◄── Redis Streams   │
│  └─ outbox relay → notification senders   │
└───────┬───────────────────┬───────────────┘
        │                   │
 Postgres 17 + PostGIS    Redis 7
 (source of truth)        (streams, pub/sub, locks,
                           rate limits, cache)
        │
 OSRM (self-hosted, OpenStreetMap) for road distance & detour
```

**Why a modular monolith first:** one deployable keeps transactions simple and the project finishable. Modules communicate through well-defined services and events, so the matching worker and the realtime gateway can be split into separate deployments later (and the doc can show that split as the scaling step).

### Modules (Java packages)

| Package | Responsibility |
|---|---|
| `tenant` | Tenants, allowed domains, settings, plans |
| `user` | Users, OTP sign-in, JWT |
| `trip` | Trip requests: create, cancel, list |
| `group` | Ride groups, membership, lifecycle state machine |
| `matching` | Candidate search, scoring, group formation, workers |
| `chat` | Messages, WebSocket topics |
| `outbox` | Transactional outbox + relay to Redis Streams |
| `notify` | Email notifications: event consumer, planner, dispatcher |
| `ratelimit` | Token-bucket rate limits in Redis: per address, user, endpoint and tenant |
| `safety` | Blocking, reports, suspension and the admin review queue |
| `common` | Tenant context, errors, idempotency |

## 7. Data model

All tables carry `tenant_id`. Times are `timestamptz` in UTC.

```
tenants(id, slug, name, allowed_domains[], settings jsonb, plan, created_at)
users(id, tenant_id, email, display_name, gender, rating_avg, rating_count, created_at)
trip_requests(
  id, tenant_id, user_id,
  origin_lat, origin_lng, origin_label,
  dest_lat,   dest_lng,   dest_label,
  origin_geo  geography(Point)  GENERATED from lat/lng,
  dest_geo    geography(Point)  GENERATED from lat/lng,
  depart_earliest, depart_latest,
  depart_window tstzrange GENERATED,
  bags, seats, women_only,
  status (PENDING|MATCHED|CANCELLED|EXPIRED),
  group_id, version, created_at)
ride_groups(id, tenant_id, status, capacity, seats_taken,
            dest_label, depart_at, confirm_deadline, version, created_at)
group_members(group_id, trip_request_id, user_id, confirmed_at, joined_at)
messages(id, tenant_id, group_id, user_id, body, created_at)
fare_splits(group_id, user_id, amount_paise, paid_at)
outbox_events(id, tenant_id, aggregate_type, aggregate_id, event_type,
              payload jsonb, created_at, published_at)
idempotency_keys(key, tenant_id, user_id, response_hash, created_at)
```

**Indexes and why they exist**

| Index | Serves |
|---|---|
| `GIST (dest_geo)` on `trip_requests` | "pending requests whose destination is within R metres" |
| `GIST (depart_window)` | "windows that overlap mine" (`&&` operator) |
| `(tenant_id, status)` partial `WHERE status='PENDING'` | Matching only ever scans pending requests of one tenant |
| `UNIQUE (trip_request_id)` on `group_members` | **Hard guarantee**: a request can be in at most one group |
| `(group_id, created_at)` on `messages` | Chat history pagination and reconnect catch-up |
| `(published_at) WHERE published_at IS NULL` on `outbox_events` | Relay polls only unpublished events |

## 8. Matching

### 8.1 Candidate search
For a new request `r`:

```sql
SELECT ... FROM trip_requests c
WHERE c.tenant_id = :tenant
  AND c.status = 'PENDING'
  AND c.id <> :r
  AND ST_DWithin(c.dest_geo,   :r_dest,   :destRadiusM)
  AND ST_DWithin(c.origin_geo, :r_origin, :originRadiusM)
  AND c.depart_window && :r_window
  AND (NOT :women_only OR c.women_only)
LIMIT 50;
```

Plus open groups (`status IN ('OPEN','FORMING')`) with free seats near the same destination and departure time.

### 8.2 Scoring
Score in `[0, 1]`, weighted sum of:

- **Time overlap**: overlap minutes / shorter window.
- **Destination closeness**: `1 − dist(destA, destB) / destRadius`. v2 replaces this with OSRM detour ratio: `(route A→B via both drops) / (direct route)`.
- **Capacity fit**: seats and bags within vehicle limits (hard constraint: reject if not).
- **Preferences**: women-only is a hard filter; ratings are a small bonus.

Candidates below a threshold (e.g. 0.55) are not grouped.

### 8.3 Group formation
Optimal grouping is a set-packing problem (NP-hard). We use two complementary strategies:

1. **Instant greedy**: on `trip.created`, join the best-scoring open group with space, else form a new group with the best candidate(s).
2. **Batch re-optimization** every N minutes during spikes: take all pending requests in a bucket, sort by window start, greedily pack groups up to capacity maximizing total score.

Trade-off: instant matching gives fast feedback; batch matching gives better groups when many requests arrive at once. Both are written as pure functions (`GreedyGrouper`) so they are unit-testable without a database.

### 8.4 Concurrency: never put one person in two groups
Two workers could pick the same pending request at the same time. Defence in depth:

1. **Partitioned ownership.** Each request is published to a Redis Stream partition keyed by `hash(tenant_id, dest_geohash5) mod P`. One consumer owns a partition, so requests that could match each other are processed by the same worker sequentially.
2. **Row locks.** The worker locks candidates with `SELECT ... FOR UPDATE SKIP LOCKED`, so even after a rebalance two workers never grab the same rows.
3. **Optimistic locking** on `ride_groups.version` when adding members.
4. **Database constraint.** `UNIQUE (trip_request_id)` on `group_members` makes a double assignment impossible even if the code is wrong.

**How partitions are owned (implemented: `PartitionLeaseManager`, `MatchingWorker`).** P = 8 streams `rp:match:{p}`. Each node heartbeats into a Redis sorted set `rp:nodes`; its fair share is `ceil(P / live nodes)`. It holds a partition through a lease key `rp:lease:{p}` (SET NX with a 15 s TTL, renewed every 5 s by a compare-and-set Lua script). A node above its share releases leases; a node below it acquires free ones, so adding a node rebalances and a dead node's partitions are picked up when its leases expire. If Redis is unreachable a node drops every lease, because it can no longer prove it owns them.

**Delivery.** One Redis consumer group per stream. A message is acknowledged only after the matching transaction commits. A crashed node's unacknowledged messages are taken over with XCLAIM after 30 s idle. A message that fails 5 times goes to `rp:match:dlq`. Matching is idempotent: it re-reads the trip and does nothing unless it is still `PENDING`, so a duplicate delivery is harmless.

**Lock order.** Always group row, then trip rows. The worker therefore reads the trip without a lock first, locks the best-scoring group, then the trip. It tries only the best group: locking a second group while holding a trip lock would break the order. If no group fits, it locks nearby pending trips with SKIP LOCKED and runs the greedy grouper on them plus the new trip.

**Chaos test** (`MatchingIntegrationTest`): a fake node takes all leases, reads four trip events and dies without acknowledging. The surviving node takes over the partitions, claims the stranded messages and puts the four trips into exactly one cab. A duplicate delivery afterwards changes nothing, and invariant queries check that seat counts and memberships agree.

### 8.5 Idempotency
Every authenticated `POST` under `/api/v1` accepts an `Idempotency-Key` header (`IdempotencyFilter`). The key and the response are stored for 24 h, scoped to (tenant, user); a retry returns the original response with `Idempotent-Replayed: true` instead of acting twice.

- The key is claimed with `INSERT ... ON CONFLICT DO NOTHING` *before* the request runs, so two concurrent requests with one key cannot both run: the second gets 409 while the first is in progress.
- The stored request hash (method, path, body) detects a key reused for a different request: 422.
- 5xx responses are not stored and the key is freed, so a retry after a server error runs again.

## 9. Group lifecycle

```
          join/match              all confirmed or            booked
 OPEN ───────────────► FORMING ─── deadline w/ ≥2 ───► LOCKED ─────► BOOKED ──► COMPLETED
  │                      │         confirmed              │
  │                      │ deadline, <2 confirmed         │ everyone left
  └──────────────► EXPIRED ◄──────┘                       └──────► CANCELLED
```

- Transitions are enforced in one place (`GroupStatus.canTransitionTo`) and persisted with optimistic locking.
- A group becomes `FORMING` as soon as it has two members. Its confirm deadline is `min(now + 12 h, window start − 1 h)`, never less than 15 min away; a late joiner extends it to at least 15 min.
- `POST /groups/{id}/confirm`: when every member has confirmed, the group `LOCKS` at once. Phone numbers are shown only to members of a `LOCKED` (or later) group.
- **Deadlines (implemented: `GroupDeadlineSweeper`).** The design first proposed a Redis sorted set of due times. The implementation keeps Postgres as the only source of truth instead: a partial index on `confirm_deadline WHERE status = 'FORMING'` and a sweeper that locks the next overdue group with `FOR UPDATE SKIP LOCKED`, processes it in its own transaction and repeats. This is safe with any number of nodes, and a crash loses nothing: the group stays overdue until the next sweep. There is no second store to keep in sync, which costs one indexed query every 5 s.
- At the deadline, members who did not confirm are assumed not to be travelling and their trips become `EXPIRED`. With two or more confirmed members the group locks. Otherwise it expires, and the confirmed member's trip goes back to `PENDING` with a `trip.released` event, so the matcher tries again.
- A user who leaves goes back to `PENDING` without a `trip.released` event: they chose to leave, so the matcher should not drop them straight back into a group.

## 10. Reliable notifications: transactional outbox

### 10.1 Outbox and relay

Every state change writes an `outbox_events` row **in the same transaction** as the change. A relay (`OutboxRelay`) locks the oldest unpublished rows with `FOR UPDATE SKIP LOCKED` (so several nodes can relay at once), XADDs them to Redis Streams and marks them published in the same transaction. Trip events (`trip.created`, `trip.released`) carry a `partition_key` column and go to their matching partition; every event also goes to the capped stream `rp:events` for notification consumers (email / web push / WhatsApp later).

- Crash before commit → neither change nor event exists.
- Crash after commit, before send → relay resends on restart.
- Duplicate sends are prevented by consumers deduplicating on `event id`.

### 10.2 Email notifications

Without them a student only learns they were matched if the app happens to be open, and a group whose members never look again just expires. The notifier turns events into emails in two decoupled stages:

```
rp:events ──XREADGROUP "notifier"──▶ NotificationPlanner ──INSERT … ON CONFLICT DO NOTHING──▶ notifications
                                                                                                 │
                                    SMTP ◀── NotificationDispatcher (claim with a lease, send, record) ◀┘
```

1. **Consumer** (`NotificationConsumer`): every node joins the consumer group `notifier` on `rp:events`, so each event goes to one node. It is acknowledged only after the planner's transaction committed; entries a dead node left pending are claimed after 30 s; an event that fails 5 times goes to `rp:notify:dlq`.
2. **Planner** (`NotificationPlanner`): decides who hears about what, from the **current** state rather than the event alone, because events are handled late and at least once. A "you're matched" for a group that has since locked is skipped (the "confirmed" email covers it), a member who has left gets nothing, a released trip that was matched again gets only the new match. It writes one row per recipient with the email already rendered, keyed `UNIQUE(event_id, user_id)`: a redelivered event inserts nothing.
3. **Dispatcher** (`NotificationDispatcher`): SMTP takes seconds, so it never runs inside a transaction. A short transaction claims due rows (`FOR UPDATE SKIP LOCKED`, then pushes `next_attempt_at` forward by a 2-minute lease), the emails go out with no connection held, and a second short transaction records the result. Failures retry at 30 s, 2 min, 10 min and 30 min, up to 5 attempts; a malformed address fails at once. If a node dies mid-send the lease runs out and another node retries, so delivery is at least once (an email can rarely arrive twice, never zero times).

| Event | Who gets an email |
|---|---|
| `group.created` (matcher formed a group) | every member: matched, riders, confirm-by deadline |
| `group.member_joined` | the joiner if the matcher placed them; the others: who joined |
| `group.member_left` | the remaining members |
| `group.locked` | everyone: confirmed, phones shared, book the cab |
| `group.booked` / `fare.corrected` | every rider but the payer: their share |
| `fare.paid` (by the rider) / `fare.unpaid` | the payer / the rider |
| `trip.expired` (did not confirm) / `trip.released` (group failed, back in the pool) | that trip's owner |

**Guards.** Events and unsent emails older than 6 hours are dropped: after an outage nobody wants "you're matched" for a ride that has left. Users can turn notifications off in their profile (sign-in codes are always sent). Names and place labels are user input, so they are HTML-escaped and stripped of line breaks before they reach a subject header. Addresses in logs are masked. At Brevo's free 300 emails/day this covers roughly 50 rides a day; past that, a paid tier or batching becomes necessary.

**Later:** a reminder an hour before the confirmation deadline, web push for instant delivery, and a daily digest instead of per-event emails for busy users.

## 11. Real-time

- Spring WebSocket + STOMP. Topic per group: `/topic/groups/{groupId}`.
- App nodes are stateless; a message posted on node A is persisted, then broadcast through Redis pub/sub so subscribers on node B receive it.
- On reconnect the client sends `lastMessageId`; the server replays newer messages from Postgres.
- Authorization: subscribing to a group topic requires membership (checked in a channel interceptor).

## 12. Multi-tenancy

- **Isolation:** every query filters by `tenant_id` from the authenticated JWT (never from the request body). Milestone 2 adds Postgres **row-level security** (`SET app.tenant_id` per transaction + `FORCE ROW LEVEL SECURITY`) as a second line of defence.
- **Onboarding:** a tenant admin signs up, verifies a domain (DNS TXT or admin email), adds preset places, sets rules.
- **Noisy neighbours:** per-tenant rate limits (token bucket in Redis, section 13.1) and per-tenant stream partitions so one big college's holiday spike cannot starve others.
- **Plans:** Free (colleges, up to N active users) and Paid (companies; per active user per month). Limits enforced in the service layer.
- **Analytics per tenant:** trips, match rate, money saved, estimated CO₂ saved.

## 13. Security and safety

- Email OTP: 6 digits, 10 min expiry, 5 attempts, rate-limited per email; codes stored hashed with a server-side pepper.
- OTP delivery (`SmtpOtpSender`): sent only after the code's transaction commits, on a bounded background pool with retry and backoff for transient SMTP errors (bad credentials fail fast). Codes never reach production logs, and startup refuses the dev-only log sender elsewhere. Recipients are masked in logs. The code is deliberately *not* put in the outbox: that table is durable and replicated, and a plaintext code there would outlive its 10-minute life. A lost email costs a resend after the 60 s cooldown.
- JWT access tokens (15 min) + refresh tokens (rotating, stored hashed).
- Phone numbers revealed only to members of a `LOCKED` group.
- Women-only groups as a hard filter; ✅ block and report users, suspension (section 13.2); ratings later.
- OWASP basics: validation on all inputs, no secrets in code, parameterized queries, CORS restricted.

### 13.1 Rate limiting

Token buckets in Redis. A bucket holds up to *capacity* tokens (the burst), each request takes one, and one comes back every *refill interval*, so short bursts pass and only a sustained rate is refused. A fixed window ("100 per minute") would let a client send 200 requests within a second across the window boundary; a token bucket has no boundary.

| Policy | Bucket per | Applies to | Default (burst, then sustained) |
|---|---|---|---|
| `otp-ip` | client address | `/auth/otp/request`, `/auth/otp/verify` | 60, then 360/h |
| `auth-ip` | client address | every unauthenticated call (`/auth/**`, `/admin/**`) | 300, then 5/s |
| `api-user` | user | every authenticated call | 120, then 2/s |
| `write-user` | user | authenticated POST/PUT/PATCH/DELETE, except chat | 30, then 30/min |
| `trip-create` | user | `POST /trips` (each trip costs matching work) | 10, then 20/h |
| `chat-user` | user | chat messages over REST **and** WebSocket | 20, then 1/s |
| `tenant` | organization | every authenticated call of one tenant together | 2000, then 100/s |

- **All buckets of a request in one atomic step.** `POST /trips` draws on four buckets (user, writes, trips, tenant). One Lua script (`token_bucket.lua`) checks them all and charges either all of them or none, in one round trip. Atomic, so two app nodes serving the same user at the same moment cannot both spend the last token; all-or-nothing, so a request refused by the tenant bucket does not also use up the user's own budget. The script reads the clock with Redis `TIME`, so app nodes with drifting clocks still agree. Keys expire once their bucket would be full again, so idle users take no memory.
- **Where it runs.** A servlet filter after JWT verification (the user and tenant are known) and **before** the idempotency filter, so a refused request never claims an `Idempotency-Key`, and the client can retry later with the same key. Chat is limited inside `ChatService` instead, because WebSocket SEND frames never pass through HTTP filters.
- **Responses.** 429 as a problem document with `Retry-After` (when the emptiest bucket has a token again) and a message a person can read ("please try again in 40 seconds"). Allowed responses carry `RateLimit-Limit` / `RateLimit-Remaining` for the bucket closest to empty.
- **Client address.** Tomcat takes it from Caddy's `X-Forwarded-For` and trusts that header only from private-network proxies, so a client cannot choose its own address. IPv6 is limited per /64, the block one customer usually gets, since anyone can rotate addresses inside it.
- **Campus NAT.** A whole hostel can reach us from one address, so the per-address limits are loose: they stop a script spraying codes across many emails, not a busy campus. The strict limits are per email in Postgres (one code per 60 s, a few per hour, 5 wrong guesses per code), and they do not depend on Redis.
- **Fails open.** If Redis is down, requests are allowed, a warning is logged (at most once a minute) and the metric `ridepool.ratelimit.errors` counts them. Losing the limiter for a while is better than losing the API; the safety-critical limits above remain in force. Refusals are counted per policy in `ridepool.ratelimit.refused`.
- **Later:** per-plan limits (a paid tenant gets a bigger `tenant` bucket), an allowlist for a campus's known NAT addresses, and hash-tagged keys if Redis becomes a cluster (one script may only touch keys in one slot).

### 13.2 Blocking, reporting and suspension

Members ride with people they may not know, so they need two tools: **block** ("never put me with this person again") and **report** ("someone should look at this").

**Blocking** is private (the other person is never told) and is enforced where groups are made, not only in the UI:

- **Automatic matching.** Before grouping a candidate set, one query fetches the blocked pairs among all its riders (`user_blocks` with both columns `IN (...)`). The greedy grouper takes a "must stay apart" predicate and skips a candidate who conflicts with anyone already in the forming group. A block holds in both directions: if A blocked B, B is also never matched into A's ride.
- **Existing groups.** Joining an open group (by the worker or by hand) checks the joiner against everyone in it. Suggestions leave those groups out, and a direct join gets a deliberately vague 409 ("You can't join this group"), so the blocked person cannot work out who blocked them.
- **Not retroactive.** A block does not change groups the two are already in. The UI says so: leave the group if you don't want to ride together. Pulling one person out silently would break a ride the others planned around.

**Reporting** is tied to a shared ride: you can report someone only from a group you're in, and only if they are in it or wrote in its chat (they may have left). Nobody can file reports against arbitrary members of their organization. A report can also block in the same step. A second open report by the same person about the same person is not stored (a partial unique index backs this up), so repeating it does not count twice.

**Suspension** happens when an admin decides, or automatically once **3 different people** have open reports about someone within 30 days (configurable; 0 turns it off). Every reporter is a verified member of the same organization who shared a ride with that person, which makes three independent reports a strong signal. It still goes to a person for review: automatic suspensions keep their reports open in the admin queue, and lifting a suspension dismisses them (otherwise the next report would find them open and suspend again). In one transaction, suspending:

1. marks the user suspended: signing in is refused from then on;
2. revokes every refresh token;
3. cancels their pending trips (so matching never offers them), then takes them out of groups still forming; the others get the usual "someone left" email. Pending trips go first: if the worker is grouping one of them at that moment, the row lock makes us wait, and the group it ended up in is then visible to the next step. LOCKED and BOOKED groups are left alone, since that ride is arranged; the admin contacts those riders;
4. after commit, writes `rp:suspended:<user>` to Redis with a TTL of the access-token lifetime plus a minute.

That last step is how a stateless JWT is revoked. A filter (and the WebSocket CONNECT check) refuses any user with the key, so a suspension takes effect on the next request, not up to 15 minutes later. The key only needs to outlive the longest access token still in use: after that the token has expired and cannot be refreshed. So the deny list stays as small as the number of recent suspensions and cleans itself up. If Redis is down, the gap is back to at most 15 minutes, while sign-in and refresh are still refused by Postgres.

**Review** is the platform admin API for now (`/api/v1/admin/reports`, dismiss, suspend, unsuspend; reachable only from the server, see DEPLOY.md). Moderators per tenant, with their own sign-in, come with tenant admin roles. Also later: emailing the suspended user, an appeal flow, and ratings after each ride.

## 14. Fare split

RidePool never holds or moves money. It records who owes whom and hands out UPI deep links.

**Flow.** Once a group is LOCKED, one member books the cab (Uber, Ola, auto), pays, and enters the total. The group becomes BOOKED (`booked_by`, `total_fare_paise`, `booked_at` on `ride_groups`) and one `fare_splits` row is written per rider. The payer's own row is marked paid straight away. Every other rider sees "You owe ₹X to Asha" with:

- a **Pay with UPI** button: `upi://pay?pa=<payer VPA>&pn=<name>&am=<rupees>&cu=INR&tn=RidePool: <destination>`. On a phone it opens GPay, PhonePe, Paytm or BHIM with everything filled in, and the rider approves with their own UPI PIN.
- the payer's UPI ID with a copy button, for desktop and for apps that ignore links.
- **I've paid**. The payer can also mark a share **Received**, or **Undo** one that never arrived.

The response carries a `settled` flag when everyone has paid. The group itself stays BOOKED; COMPLETED is reserved for after the ride.

**Split rule.** Shares are weighted by seats: someone travelling with a friend pays for two. Amounts are integer paise and never floats. Each share is first rounded down (`total × seats / totalSeats`), then the few leftover paise go one each to the largest fractional remainders, ties going to whoever joined first. The shares always add up to the total exactly; a property test checks this over 2,000 random fares. Example: ₹1,000.01 over 1 + 2 + 1 seats gives 250.00 / 500.01 / 250.00.

**Rules and races.**

- Only members can see or touch the fare. Outsiders, including people from the same campus, get a 404 rather than a 403, so group IDs leak nothing.
- Every write locks the group row first (`SELECT … FOR UPDATE`). If two members record the fare at the same moment, one wins and the other gets 409 "already recorded"; the web app then simply shows the winner's booking.
- The payer must have a UPI ID on their profile. The fare must be between ₹1 and ₹20,000, to catch typos.
- A rider can mark only their own share; the payer can mark anyone's.
- The payer can correct a mistyped fare only until someone else has paid, so nobody ends up having paid the wrong amount.
- The UPI ID is validated (`handle@provider`, also enforced by a DB CHECK constraint). It goes into the link as-is, so a crafted ID such as `x@ok&am=1` cannot inject link parameters. Name and note are percent-encoded and cut to 50 characters.
- The payer's UPI ID and phone number are shown only to co-riders of a booked group.

**Later:** splitting by each rider's distance when drop points differ (OSRM direct-route ratio) and a reminder notification for unpaid shares.

## 15. Observability and operations

- Spring Boot Actuator + Micrometer → Prometheus → Grafana (free tier).
- Key metrics: match rate, time-to-match (p50/p99), requests pending by bucket, outbox lag, WebSocket connections, API latency/error rate.
- Structured JSON logs with `tenant_id`, `request_id`.
- **CI/CD (done, [DEPLOY.md](DEPLOY.md)):** GitHub Actions runs the Testcontainers suite and the frontend build on every push. On `main` it builds amd64 and arm64 images (built natively, copied into per-arch runtime images), pushes `:<sha>` to GHCR, and deploys over SSH with a pinned host key: `docker compose up -d --wait` on one VM, then a smoke test against `/healthz`. Rollback means setting the previous SHA tag. Chose Docker Compose on one VM over k3s: a single node gives nothing to orchestrate, and compose healthchecks plus `--wait` provide safe rollouts. k3s becomes worth it with a second node.
- **Edge:** Caddy terminates TLS (automatic Let's Encrypt) and serves `/api` and `/ws` from the same origin as the pages. Actuator runs on a separate port and is exposed only as `/healthz`. The admin API is blocked at the proxy.
- **Backups:** nightly `pg_dump` (custom format, 14 kept) via `deploy/backup.sh`; copying them off-box (object storage) is still manual.

## 16. Load testing plan (k6)

1. Seed 50 tenants × 2,000 users.
2. Ramp to 10k trip requests in 10 minutes, concentrated around 3 destinations and 2 time windows (holiday pattern).
3. Measure: API p99, time-to-match p99, match rate, double-assignment count (must be 0), outbox lag.
4. Chaos run: kill a matching worker mid-test; verify no lost or duplicated assignments.

## 17. Milestones

| Week | Deliverable |
|---|---|
| 1–2 | ✅ OTP sign-in + JWT, tenants, post/cancel trips, manual browse & join, chat (single node) |
| 3–4 | ✅ Matching workers on Redis Streams (leases, XCLAIM, DLQ), PostGIS search, confirmations + deadlines, outbox relay, idempotency keys, chaos test |
| 5 | ✅ Fare split + UPI links, ✅ CI/CD (multi-arch images, SSH deploy, Caddy HTTPS), ✅ email notifications. ✅ block/report/suspend. Still to do: deep links to Uber/Ola, ratings |
| 6 | **Pilot at IIIT-B before the next long weekend / semester break** |
| 7 | Second tenant, **Postgres RLS** (needs a bypass path for the cross-tenant workers), ✅ rate limits, k6 load tests, Grafana dashboards |
| 8 | Write-up: design doc final, case study with real numbers, demo video |

## 18. Open questions

- Batch interval during spikes: fixed (2 min) or adaptive to queue depth?
- Should users be allowed to pick a group manually, or only accept/reject suggested matches?
- OSRM on the free VM: India extract needs ~8–10 GB RAM to preprocess; may need to use a Karnataka-only extract.
