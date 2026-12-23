# Paygenix

A consumer wallet built as a portfolio project: virtual cards, card-to-card transfers, phone payments with cashback,
Stripe top-ups, identity verification with admin review and promo stories. It is a demo: no real money moves and the
texts are not legal documents.

- **Backend:** Spring Boot 4 (Java 21), PostgreSQL (Flyway), Redis, S3-compatible storage (MinIO), Stripe (test mode).
- **Frontend:** React 19 + TypeScript + Vite in [`frontend/`](frontend), typed API client generated from the OpenAPI spec.

## What it does

| Area | Highlights |
|---|---|
| Accounts | Email sign-up with a code, password login, Google sign-in (one-time code exchange), per-device sessions with rotating refresh tokens in an httpOnly cookie, sign out one device or everywhere |
| Security | 6-digit transaction PIN with lockout, change PIN and change email by emailed codes (the old address confirms too), rate limits in Redis, RFC 9457 problem details with stable `code`s, RBAC for admin APIs |
| Money | Double-entry ledger (every movement sums to zero), configurable commission and cashback, idempotency keys on every money request, row locking against overspending, decimal strings end to end |
| Phone payments | Pay a phone number through an operator adapter; a mock operator refuses numbers ending in 000 and times out on 999, and nothing is charged then |
| Cards | Virtual cards with Luhn-valid numbers; only an HMAC and the last four digits are stored; the full number is shown once |
| Top-ups | Stripe Checkout; the balance changes only after a signature-verified webhook, exactly once |
| Verification | Identity document upload to a private bucket, manual admin review (approve / reject with a reason), decision by email |
| Admin | Identity reviews, promo stories, problem reports by status, find and lock or unlock users (locking signs them out everywhere) |
| Stories | Promo stories published by admins, viewed in a full-screen viewer, view counts |
| Legal | Versioned Terms and Privacy; money moves wait until the current versions are accepted |

## Run it locally

Requirements: Java 21, Maven, Node 22, Docker.

```bash
cp .env.example .env    # then fill in DB_PASSWORD, JWT_SECRET, CARD_PAN_HMAC_KEY, MINIO_*; see the comments
```

```bash
docker compose up -d postgres-db redis
```

```bash
./mvnw spring-boot:run
```

```bash
cd frontend && npm ci && npm run dev    # http://localhost:3000
```

Optional pieces, each switched off cleanly when not configured:

- **Mail** (`MAIL_*`): codes are sent by SMTP. Any local SMTP catcher works for development.
- **Storage** (`MINIO_*`): `docker compose --profile local up -d storage storage-init` (SeaweedFS; creates the buckets `stories`, `profile` and private `kyc`), or any S3-compatible store.
- **Google sign-in** (`GOOGLE_*`).
- **Stripe top-ups** (`STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`): without them top-ups answer `503 TOP_UP_UNAVAILABLE`. Locally: `stripe listen --forward-to localhost:8000/api/v1/stripe/webhook` prints the webhook secret. Pay with the test card `4242 4242 4242 4242`.

An admin is a user with the `ADMIN_ROLE` row in `user_roles`; the frontend then shows **Review** (identity documents, promo stories, problem reports, users).

## Tests

```bash
./mvnw test             # integration tests with Testcontainers (needs Docker)
```

```bash
cd frontend && npm run typecheck && npm run lint && npm test
```

End-to-end with Playwright against the running stack (sign-up, transfer, pay, change PIN, admin tools); setup in
[`e2e/README.md`](e2e/README.md):

```bash
cd e2e && npx playwright test
```

`OpenApiSnapshotTest` fails when the API changed but `frontend/openapi.json` did not; refresh it with
`UPDATE_OPENAPI=true ./mvnw test -Dtest=OpenApiSnapshotTest`, then `npm run api:generate` in `frontend/`.

## Documentation

- [Roadmap and key decisions](docs/ROADMAP.md)
- [Frontend screens and the API each uses](docs/frontend/screens.md)
- [ADR 0001: frontend stack](docs/adr/0001-frontend-stack.md)
- API reference: start with `SWAGGER_ENABLED=true` and open `/swagger-ui.html`.

## Deploying

One server runs the whole stack from `docker-compose.yaml`; the step-by-step runbook (server hardening, DNS, `.env`,
Stripe webhook, backups, updates) is [`docs/DEPLOY.md`](docs/DEPLOY.md):

```bash
docker compose --profile storage --profile tls up -d --build
```

- **caddy** (profile `tls`): TLS with automatic Let's Encrypt certificates for `APP_DOMAIN` and `MEDIA_DOMAIN` (or,
  without a domain, a self-signed one for the server's IP), the only service published to the internet ([`ops/caddy/Caddyfile`](ops/caddy/Caddyfile)).
- **paygenix-web**: nginx with the frontend build, the same-origin `/api` and Google sign-in proxy, a strict CSP and
  long-lived caching for hashed assets ([`frontend/nginx/`](frontend/nginx)). It believes `X-Forwarded-*` only from
  Caddy, and the API only from nginx, so rate limits see the real client.
- **paygenix-app** (published on 127.0.0.1 only), **postgres-db**, **redis**, and **storage** (profile `storage`:
  SeaweedFS as the S3 store; `storage-init` creates the buckets `stories`, `profile` and private `kyc`).
- Run new Flyway migrations with the old version stopped (single instance).

### Monitoring

- Health and metrics are on the API's management port (`MANAGEMENT_PORT`, default 8081), reachable on the compose
  network only: `/actuator/health/readiness` (database and Redis; Docker's health check), `/actuator/health/liveness`
  and `/actuator/prometheus`. The app refuses to start if that port equals the API port.
- `docker compose --profile monitoring up -d prometheus` scrapes it ([`ops/prometheus/`](ops/prometheus)); open
  `127.0.0.1:9090` on the server through an SSH tunnel. Besides the HTTP, JVM, Hikari and Redis metrics there are
  `paygenix_auth_logins_total{outcome}` and `paygenix_ledger_postings_total{kind,currency}`.
- Every request has an id: nginx sets `X-Request-Id`, the API prints it in each log line as `[id]` and returns it in
  the response, and the nginx access log ends with `rid=<id>`.

The GitHub deploy workflow is manual and deploys only commits of `main` with a green CI run (end of `docs/DEPLOY.md`).
