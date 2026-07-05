# Local runbook

This runbook is the shortest reliable path for running, verifying, and recovering
`oidc-service-reference` locally. It assumes Docker Compose, Java 26, Node 26.3.0, pnpm 11.7.0,
and curl.

## Before a live run

Check disk first. The full live stack builds Java images, starts Postgres, Keycloak, APISIX,
Valkey, four domain services, and a Vite server. A cold live run needs real headroom.

```sh
df -h /System/Volumes/Data
```

Recommended minimums:

| Run | Suggested free space |
| --- | --- |
| Static verifier only | 3 GiB |
| Warm live verifier (`LIVE_ALL_SKIP_UP=1`) | 4 GiB |
| Cold full live verifier | 7 GiB or more |

When disk is tight, prefer a warm loop: bring the stack up once, iterate on targeted tests, and run
`LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh` for final live acceptance.

## First-time setup

```sh
sh scripts/bootstrap.sh
```

What it does:

- checks hard prerequisites
- installs frontend dependencies with pnpm
- does not install global tools

If Node is not exactly the pinned version, pnpm may warn. The repo pins Node 26.3.0 and pnpm 11.7.0
for reproducibility; local Node 24 can run many checks but is not the reference version.

## Start the stack

```sh
sh scripts/up.sh
cd frontend && corepack pnpm run dev
```

Open:

- SPA: `http://127.0.0.1:5173`
- Gateway: `http://127.0.0.1:9080`
- Keycloak admin: `http://localhost:8080` (`admin` / `admin`)

Seeded users:

| User | Password | Notes |
| --- | --- | --- |
| `alice` | `alice` | customer |
| `bob` | `bob` | customer |
| `merchant` | `merchant` | member of `/merchants`, receives `catalog:write` |

Stop the stack:

```sh
sh scripts/down.sh
```

`down.sh` removes containers and the Compose network but keeps volumes. Use a volume reset only when
you intentionally want a fresh local database.

The Postgres init script creates one database login per service (`catalog_app`, `cart_app`,
`order_app`, `payment_app`). If you are reusing an older local `postgres-data` volume from before
those roles existed, recreate the volume (`docker compose down -v && sh scripts/up.sh`) or apply an
equivalent local repair before expecting the service-role harness check to pass.

## Verification ladder

Run static first. It is cheaper and catches most code and architecture mistakes before the Docker
stack spends disk.

```sh
sh scripts/verify-all.sh
```

Then run frontend checks:

```sh
sh scripts/verify-frontend.sh
```

Then run live security acceptance, including the browser token-boundary proof:

```sh
sh scripts/verify-live-all.sh
```

If the stack is already running:

```sh
LIVE_ALL_SKIP_UP=1 sh scripts/verify-live-all.sh
```

Full browser workflow E2E against an already-running stack and Vite server:

```sh
cd frontend
E2E_FULL_STACK=1 pnpm exec playwright test tests/e2e --workers=1
```

The complete local acceptance set is:

```sh
git diff --check
sh scripts/verify-all.sh
sh scripts/verify-frontend.sh
sh scripts/verify-live-all.sh
cd frontend && E2E_FULL_STACK=1 pnpm exec playwright test tests/e2e --workers=1
```

Keep Maven-cleaning verifiers sequential. Running multiple reactor-cleaning gates at once can delete
each other's build outputs and produce misleading compile failures.

## Targeted loops

Use these when working inside one area:

| Area | Command |
| --- | --- |
| Security common | `sh scripts/verify-commerce-security-common.sh` |
| Web starter | `sh scripts/verify-commerce-web-starter.sh` |
| Cart service | `sh scripts/verify-cart-service.sh` |
| Catalog service | `sh scripts/verify-catalog-service.sh` |
| Order service | `sh scripts/verify-order-service.sh` |
| Payment service | `sh scripts/verify-payment-service.sh` |
| Architecture only | `sh scripts/verify-architecture.sh` |
| Frontend only | `cd frontend && pnpm run typecheck && pnpm exec vitest run` |

Live security harnesses can also be run directly against an already-running stack:

```sh
CART_SECURITY_SKIP_UP=1 sh tests/security/verify-cart-security-live.sh
CATALOG_SECURITY_SKIP_UP=1 sh tests/security/verify-catalog-security-live.sh
ORDER_PAYMENT_SECURITY_SKIP_UP=1 sh tests/security/verify-order-payment-security-live.sh
```

Run them sequentially. They recreate auth-service and restart APISIX as part of their setup.

## Common failures and recovery

### Docker is not reachable

Symptom:

```text
Cannot connect to the Docker daemon
```

Recovery:

1. Start Docker Desktop or the selected Docker runtime.
2. Re-run `docker compose ps`.
3. Re-run the verifier.

### Disk is nearly full

Symptoms:

- Docker build fails with `no space left on device`
- shell commands fail with ENOSPC
- services become unhealthy during a cold live run

Recovery:

```sh
sh scripts/down.sh
docker system df
```

Prune only when you intentionally want to remove unused Docker objects:

```sh
docker system prune -af
```

Use `--volumes` only when you are comfortable losing local databases and cached state:

```sh
docker system prune -af --volumes
```

After a large prune on Docker Desktop, wait for the host filesystem to reclaim space before starting
another cold run. `df -h /System/Volumes/Data` can lag behind Docker's own reclaim report.

### Flyway checksum mismatch in a local dev database

Symptom:

```text
Migration checksum mismatch
```

Meaning: the local persisted dev volume contains an older migration checksum than the source tree.
For this reference stack, the usual recovery is a fresh local database:

```sh
docker compose down -v
sh scripts/up.sh
```

Do not use this pattern as production migration guidance; it is a local reference reset.

### APISIX or Keycloak is slow to become healthy

Symptoms:

- `scripts/up.sh` waits on Keycloak or APISIX
- `/auth/me` does not respond immediately after a restart

Recovery:

```sh
docker compose ps
docker compose logs keycloak --tail=100
docker compose logs apisix --tail=100
docker compose restart apisix
```

APISIX can be slow on a loaded local Docker runtime. Prefer warm-stack loops over repeated
`down` / `up` cycles.

### Frontend port is already in use

Symptom:

```text
Port 5173 is already in use
```

Recovery:

```sh
pkill -f "vite --host 127.0.0.1"
cd frontend && corepack pnpm run dev
```

### Catalog E2E create returns 409

The E2E suite now uses per-run SKUs, but a manually-created product can still collide with a
previous local experiment. Either use a new SKU or reset the local catalog database.

For a surgical dev cleanup:

```sh
docker compose exec -T postgres psql -U commerce -d catalog_db \
  -c "DELETE FROM products WHERE sku LIKE 'SKU-%'"
```

### Login fails with `invalid_scope`

The `catalog:write` capability is a role conferred by the `/merchants` group, not a requestable
OIDC scope. If a login URL requests `catalog:write` in the `scope` parameter, remove that override
from the environment or config and restart auth-service/APISIX.

## Handoff checklist

Before ending a work session:

1. Run the smallest relevant verifier, and the live verifier when the change crosses service or
   browser boundaries.
2. Run `git diff --check`.
3. Update `PROGRESS.md` with changed files, verifier status, blockers, and exact next action.
4. Stop the stack with `sh scripts/down.sh` when no one is actively using it.
5. Commit accepted slices locally. Push only when the human asks.
