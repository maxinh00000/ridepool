# Deploying RidePool

One small VM runs everything in Docker. GitHub Actions tests every push, builds images for amd64 and arm64, pushes them to GitHub's container registry (GHCR), and rolls them out over SSH. Everything here fits in free tiers.

```
            push to main
                 │
     ┌───────────▼───────────┐       ┌──────────────────────────────── VM ─────────────────────────────────┐
     │ GitHub Actions        │       │  Caddy :443 (auto HTTPS)                                            │
     │  test backend (TC)    │ ssh   │   ├─ /api/*, /ws ──► backend (Spring, :8080)  ──► postgres (PostGIS) │
     │  lint+build frontend  ├──────►│   ├─ /healthz ─────► backend actuator (:8081)  ──► redis (streams)   │
     │  build+push images    │       │   └─ everything else ► frontend (Next, :3000)                       │
     │  deploy + smoke test  │       │  /api/v1/admin/* is blocked at the proxy                            │
     └───────────┬───────────┘       └─────────────────────────────────────────────────────────────────────┘
                 │ images: ghcr.io/<you>/ridepool-{backend,frontend,postgis}
```

Files: [`deploy/docker-compose.prod.yml`](../deploy/docker-compose.prod.yml), [`deploy/Caddyfile`](../deploy/Caddyfile), [`deploy/.env.example`](../deploy/.env.example), [`deploy/backup.sh`](../deploy/backup.sh), [`.github/workflows/ci.yml`](../.github/workflows/ci.yml).

## What you need

| Thing | Free option |
|---|---|
| A Linux VM with a public IP, ≥ 2 GB RAM | **Oracle Cloud Always Free**: Ampere A1 (arm64), up to 4 cores / 24 GB. Any VPS works; images are built for amd64 too. |
| A hostname | **DuckDNS** (`yourname.duckdns.org`), or a domain you own |
| SMTP for sign-in codes | **Brevo** (300 emails/day), a Gmail app password, or Resend (see README "Email") |

## 1. Create the server

1. Oracle Cloud console → Compute → Create instance. Image **Ubuntu 24.04**, shape **VM.Standard.A1.Flex** (e.g. 2 OCPU, 12 GB). Add your SSH public key.
2. Networking → the instance's subnet → Security list → add ingress rules for TCP **80** and **443** from `0.0.0.0/0` (and UDP 443 for HTTP/3).
3. Point your hostname's A record at the instance's public IP (DuckDNS: paste the IP on its dashboard). Caddy needs this before the first start to get a certificate.

SSH in and install Docker (official instructions: <https://docs.docker.com/engine/install/ubuntu/>), then:

```bash
sudo useradd --create-home --groups docker --shell /bin/bash deploy
sudo mkdir -p /opt/ridepool && sudo chown deploy:deploy /opt/ridepool
```

Oracle's Ubuntu images ship strict iptables rules. If the site is unreachable later although the security list is open, allow the ports and save:

```bash
sudo iptables -I INPUT 6 -p tcp -m multiport --dports 80,443 -j ACCEPT
sudo iptables -I INPUT 6 -p udp --dport 443 -j ACCEPT
sudo netfilter-persistent save
```

## 2. Configuration on the server

```bash
sudo -iu deploy
cd /opt/ridepool
nano .env          # paste deploy/.env.example and fill it in
chmod 600 .env
```

Generate each secret with `openssl rand -base64 48`. `IMAGE_PREFIX` is `ghcr.io/` plus your GitHub username in lowercase. Secrets live only in this file: not in the repository, not in GitHub.

## 3. A deploy key for GitHub Actions

On your own machine:

```bash
ssh-keygen -t ed25519 -f ridepool_deploy -N "" -C "github-actions deploy"
ssh-copy-id -i ridepool_deploy.pub deploy@YOUR_SERVER_IP     # or append it to ~deploy/.ssh/authorized_keys
ssh-keyscan -t ed25519 YOUR_SERVER_IP                          # the host key, for pinning
```

In the GitHub repository → Settings → Secrets and variables → Actions:

| Kind | Name | Value |
|---|---|---|
| Secret | `DEPLOY_SSH_KEY` | contents of `ridepool_deploy` (the private key) |
| Secret | `DEPLOY_KNOWN_HOSTS` | the `ssh-keyscan` output line |
| Variable | `DEPLOY_HOST` | server IP or hostname |
| Variable | `DEPLOY_USER` | `deploy` |
| Variable | `DEPLOY_DOMAIN` | the public hostname, e.g. `ridepool.duckdns.org` |

The deploy job is skipped until `DEPLOY_HOST` exists, so CI stays green before you have a server. Pinning the host key means a spoofed server never receives the registry token. Optionally add protection rules (required reviewer) to the `production` environment the first deploy creates.

## 4. First deploy

1. Actions → **PostGIS image** → Run workflow (it also runs by itself when `deploy/postgis/` changes). This publishes `ridepool-postgis`, built on the official multi-arch `postgres:17` because `postgis/postgis` has no arm64 image.
2. Push to `main`, or Actions → **CI** → Run workflow. The jobs run test → images → deploy. Deploy copies the compose file and Caddyfile to `/opt/ridepool`, pulls `IMAGE_TAG=<commit sha>`, runs `docker compose up -d --wait` (it waits for every healthcheck), then curls `https://DOMAIN/healthz` and `/login`.
3. Create your first tenant. The admin API is blocked at the proxy, so call it from inside the server:

```bash
cd /opt/ridepool
docker compose -f docker-compose.prod.yml exec backend curl -s -X POST localhost:8080/api/v1/admin/tenants \
  -H "X-Admin-Token: $(grep ^ADMIN_TOKEN .env | cut -d= -f2)" -H "Content-Type: application/json" \
  -d '{"slug":"iiitb","name":"IIIT Bangalore","domains":["iiitb.ac.in"]}'
```

Open `https://DOMAIN` and sign in with an address on that domain.

## Operations

All commands from `/opt/ridepool`. `dc` below means `docker compose -f docker-compose.prod.yml`; consider `alias dc='docker compose -f docker-compose.prod.yml'`.

| Task | How |
|---|---|
| Status / health | `dc ps`, or `curl https://DOMAIN/healthz` |
| Logs | `dc logs -f backend` (rotated: 5 × 10 MB per container) |
| Roll back | set `IMAGE_TAG=<older commit sha>` in `.env`, then `dc up -d --wait`. Every commit on main has its own image tag. |
| Change a secret | edit `.env`, then `dc up -d` (only containers whose settings changed restart) |
| Backups | `crontab -e` → `30 3 * * * /opt/ridepool/backup.sh >> /opt/ridepool/backups/backup.log 2>&1`. Keeps the last 14 dumps in `backups/`; copy them off the server now and then. |
| Restore | `dc exec -T postgres pg_restore -U ridepool -d ridepool --clean --if-exists /backups/<file>.dump` |
| Database shell | `dc exec postgres psql -U ridepool` |
| Review reports | `dc exec backend sh -c 'curl -s -H "X-Admin-Token: $ADMIN_TOKEN" localhost:8080/api/v1/admin/reports'` (open reports, oldest first; add `?tenant=<slug>`) |
| Dismiss / suspend / lift | `POST` to `/api/v1/admin/reports/<id>/dismiss`, `/api/v1/admin/users/<id>/suspend` (body `{"reason":"..."}`) or `/api/v1/admin/users/<id>/unsuspend`, same header. Someone reported by 3 different people within 30 days is suspended automatically and waits in this queue for review. |

Schema changes are Flyway migrations applied by the backend at startup; a failed migration stops the new backend from becoming healthy, so `up --wait` fails, the deploy job turns red, and you roll back the tag.

## Why it is built this way

- **One origin.** Caddy serves `/api` and `/ws` from the same hostname as the pages, so there is no CORS, cookies and tokens stay first-party, and the chat socket URL is derived from the page (`wss://<host>/ws`). The same image works on any domain.
- **Images built once, promoted by tag.** CI builds an image per commit (`:<sha>` plus `:latest`); the server only pulls. Rollback is a tag change, not a rebuild.
- **Multi-arch without slow emulation.** The jar and the Next.js output are architecture-independent, so both are built natively on the CI runner (`--platform=$BUILDPLATFORM`) and copied into amd64/arm64 runtime images. The Next.js image optimizer is off (the app has no `next/image`), which keeps native `sharp` binaries out of the image; the Dockerfile fails the build if any native module sneaks in.
- **Layered Spring Boot image.** Dependencies, loader and application code are separate layers, so a code change pushes a few hundred KB instead of the whole image.
- **Small attack surface.** Only ports 80/443 are published. Postgres and Redis have no host ports. Actuator listens on a separate port that the proxy exposes only as `/healthz` (UP/DOWN). The admin API is unreachable from the internet. Containers run as non-root users.
- **Redis is persistent and never evicts.** It holds the matching streams and partition leases: `appendonly yes`, `maxmemory-policy noeviction`.
- **Postgres image rebuilt only when its Dockerfile changes**, so routine deploys never restart the database.
