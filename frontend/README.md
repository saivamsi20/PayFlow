# PayFlow Operator Console — Frontend

Dark, multi-tenant payment-orchestration console for the PayFlow platform (Next.js 16 App Router). It talks to the Spring Boot API that lives at this repository's root (`/v1/*`) through a single typed client — no component calls `fetch` directly.

Every surface implements four states (loading skeleton / error banner + retry / artful empty state / success), every money-moving `POST` carries an `Idempotency-Key`, and amounts are integer minor units (paise/cents) end to end.

## Stack

- **Next.js 16** (App Router) · React 19 · TypeScript (strict)
- **Tailwind CSS 4** + shadcn/ui, hand-finished: glassmorphism cards, gradient wash, champagne-gold accents, `tabular-nums` amounts
- **TanStack Query** (all reads) · **Zustand** (auth store) · **Recharts** (analytics) · **Sonner** (toasts)

## Getting started

```bash
# 1. Backend (repository root)
docker compose up        # or ./mvnw spring-boot:run  — serves /v1/* on :8080

# 2. Frontend (this directory)
bun install
cp .env.example .env.local
bun run dev              # http://localhost:3000
```

For a fresh backend database, configure bootstrap administrator credentials,
RS256 JWT keys and the webhook encryption key before `docker compose up`.
Development-only fallback keys are available only with an explicitly active
`dev` or `test` profile.

## Initial sign-in

The backend does not ship demo accounts or default credentials. On a fresh
database, configure `PAYFLOW_BOOTSTRAP_ADMIN_EMAIL` and
`PAYFLOW_BOOTSTRAP_ADMIN_PASSWORD` before starting the API, then sign in with
the credentials you configured. JWT signing keys and the webhook encryption
key must also be configured unless the API is explicitly running with the
`dev` or `test` profile.

## Environment variables

| Variable | Purpose | Default |
| --- | --- | --- |
| `PAYFLOW_API_URL` | Server-side rewrite target (Spring Boot) | `http://127.0.0.1:8080` |
| `NEXT_PUBLIC_PAYFLOW_API_URL` | Browser-side API base | `/api` (dev rewrite) |
| `NEXT_PUBLIC_CHAOS_ENABLED` | Show the Chaos Lab toolbar | `true` |

## How the API wiring works

- **Dev proxy:** the browser calls relative `/api/v1/*`; `next.config.ts` rewrites to `${PAYFLOW_API_URL}/v1/*` — no CORS in development. In production, keep a reverse proxy on one origin or enable CORS on Spring for the allowed headers (`Authorization`, `Idempotency-Key`, `X-Correlation-ID`).
- **Auth:** RS256 access JWT (15 min) held in memory only; opaque refresh token (7 days, rotated, reuse revokes the family) in `localStorage`. Proactive refresh at T-60 s plus a reactive single-flight refresh-and-replay on any 401 (`src/lib/auth.ts`, `src/lib/api.ts`).
- **RBAC:** the JWT `role` claim (`PLATFORM_ADMIN`, `MERCHANT_ADMIN`, `FINANCE_MANAGER`, `DEVELOPER`) drives route guards, navigation and field-level visibility — e.g. DEVELOPER never receives wallet balances (`src/lib/rbac.ts`).
- **Errors:** all non-2xx are RFC 7807 `problem+json`, normalized into a typed `ApiError` with `code`, `correlation_id` and `Retry-After` (`src/lib/problems.ts`).
- **Idempotency:** keys are stable per action scope (create/authorize/capture/settle/refund, withdrawals) so double-clicks replay instead of double-charging; `409 IDEMPOTENCY_IN_PROGRESS` is retried at 1 s intervals (max 5).

## Map

```
src/
├── lib/            typed client (api), auth store, RBAC, query hooks, money/time formatters
├── components/pf/  PayFlow domain components (glass UI kit, charts, pills, chaos toolbar)
├── components/ui/  shadcn/ui primitives
├── app/(auth)/     login · register
├── app/(console)/  home · dashboard · payments · wallets & ledger · split rules · api keys
│                   webhooks · reconciliation · users · sub-vendors · admin · developer · settings
└── app/api/        webhook sink for signature verification
```
