# Messagi — Architecture

A multi-tenant messaging platform: a Messenger-style app for people and teams, a support inbox for
businesses, and an embeddable website chat widget. All three share one backend, one messaging
engine, one identity system and one database.

## 1. System overview

```
 Customer websites (any stack)          Team members (browser)
 ┌──────────────────────────┐           ┌────────────────────────────┐
 │ <script widget.js>       │           │ apps/web  (Next.js)        │
 │   └─ <iframe> apps/widget│           │ messenger · inbox · admin  │
 └───────────┬──────────────┘           └──────────────┬─────────────┘
             │ HTTPS + STOMP/WebSocket                  │ HTTPS + STOMP/WebSocket
             ▼                                          ▼
      ┌──────────────────── Caddy / Nginx (TLS, routing) ────────────────────┐
      │  /api/*, /ws, /v3/api-docs → backend        everything else → web    │
      └───────────────────────────────┬──────────────────────────────────────┘
                                      ▼
            ┌──────────────── backend (Spring Boot, modular monolith) ───────────────┐
            │ auth · user · organization · website · widget · visitor · contact ·    │
            │ conversation · message · attachment · notification · analytics · audit│
            └─────┬──────────────┬───────────────┬──────────────────┬───────────────┘
                  ▼              ▼               ▼                  ▼
             PostgreSQL        Redis      RabbitMQ (optional,   S3-compatible storage
           (source of truth) (cache, rate  STOMP relay for       (attachments, media)
                              limits,      multi-instance)
                              presence)
```

Principles:

- **Business logic lives only in Spring Boot.** Next.js renders UI and proxies `/api` in
  development; it has no API routes with domain logic.
- **Modular monolith.** One deployable, many modules with enforced boundaries (Spring Modulith).
  A module can be extracted into a service later because modules talk through public APIs and
  events, never through each other's tables.
- **Tenant isolation is enforced on the server**, at a single gate (`OrganizationAccess`), on every
  request. Ids from the client are never trusted on their own.
- **Persist first, then broadcast.** A message exists once it is committed to PostgreSQL;
  WebSockets only deliver it.

## 2. Repository layout

```
messagi/
├─ backend/                 Spring Boot API (Java 17 target, Spring Boot 4.2, Spring Modulith 2.2)
├─ apps/
│  ├─ web/                  Next.js 16 app: messenger, inbox, dashboard, settings
│  └─ widget/               (Phase 4) widget app rendered inside the iframe
├─ packages/
│  ├─ shared/               API contract types (TypeScript) used by web, widget and SDK
│  └─ widget-sdk/           (Phase 4) framework-free widget.js loader (CDN)
├─ infra/caddy/             Reverse proxy config
├─ scripts/                 Local setup scripts
├─ docs/                    Architecture, API, deployment, widget integration
└─ docker-compose.yml
```

## 3. Backend modules

Each top-level package under `com.universal.messenger` is a module. Types in a module's root package
are its public API; sub-packages (`internal`, `web`) are private to the module. `ModularityTests`
fails the build on violations or cycles.

| Module | Phase | Responsibility | Public API |
|---|---|---|---|
| `shared` (open) | 1 | Ids (UUIDv7), base entity, response envelope, errors, rate limiter, audit event | — |
| `user` | 1 | Accounts and profiles; owns password hashes | `UserService`, `UserAccount`, `UserSummary` |
| `auth` | 1 | Registration, login, rotating refresh tokens, JWT, email verification, password reset, sessions, security filter chain | — |
| `organization` | 1 | Tenants, membership, roles, invitations | `OrganizationAccess`, `OrganizationRole`, `Membership` |
| `notification` | 1 → 5 | Email now; in-app, browser push, preferences later | `EmailService` |
| `audit` | 1 | Append-only audit trail, cursor-paginated | (listens to `AuditEvent`) |
| `website` | 3 | Websites, domains, widget configuration, business hours | |
| `visitor` / `contact` | 4 | Anonymous visitor sessions, identified contacts | |
| `conversation` | 2 | Conversations, participants, assignment, tags, notes, status, priority | |
| `message` | 2 | Messages, replies, edits, deletes, reactions, receipts, pins, search | |
| `attachment` | 2 | Signed S3 upload/download, validation, metadata | |
| `realtime` | 2 | STOMP endpoint, authenticated subscriptions, presence, typing | |
| `team` / `assignment` | 3 | Teams, availability, routing rules | |
| `analytics` | 5 | Aggregates for dashboards | |

Dependency direction (no cycles): `auth → user, notification`; `organization → user, notification`;
`audit → organization, user`. Every module may use `shared`. Modules publish `AuditEvent`s instead
of calling `audit` directly.

## 4. Security model

**Platform users**

- Passwords hashed with bcrypt through a delegating encoder (algorithm upgradable in place).
- **Access token**: HS256 JWT, 15 minutes, held in memory by the browser (never in storage).
  It carries the user id only; organization roles are looked up per request, so removing a member
  takes effect immediately.
- **Refresh token**: 256-bit random value, stored as a SHA-256 hash, delivered only in an
  `HttpOnly; SameSite=Strict; Secure` cookie scoped to `/api/v1/auth`. Each refresh **rotates**
  it. Tokens from one login form a *family* (= a session the user can see and revoke). Replaying
  an already-rotated token revokes the whole family and is audited; a 10-second window tolerates
  two tabs refreshing at once.
- **Revocation before expiry** (Redis): a per-token deny list (logout) and a per-user
  "issued-before" cut-off (password change/reset).
- Cookie-authenticated endpoints (`/auth/refresh`, `/auth/logout`) also require an allowed `Origin`.
- Email verification and password reset use single-use hashed tokens (24 h / 30 min). Requesting
  a reset answers identically whether or not the account exists. Login compares a hash even for
  unknown emails to avoid timing leaks.
- Redis-backed rate limits on register, login (per IP and per account), refresh, forgot password,
  verification resend and invitations.

**Tenancy and authorization**

- Roles: `OWNER > ADMIN > SUPERVISOR > AGENT`. A member can only manage members ranked below them
  and only grant roles below their own. One owner per organization (database constraint).
- `OrganizationAccess.requireMember/requireRole` is called with the path's organization id and the
  token's user id in every organization-scoped use case. Non-members get **404**, so other tenants'
  existence is not revealed. Child resources are always loaded *by id and organization id*.
- Invitations: single-use hashed token, emailed; accepting requires being signed in with the
  **same, verified** email address.

**Website visitors (Phase 4)**: the widget only knows a public `websiteId`. The backend checks the
request `Origin` against the website's allowed domains and issues a short-lived visitor token
scoped to one website and one visitor. Visitors can only reach their own conversations.

**General**: RFC 9457 problem details without internal messages or stack traces; strict CORS;
`frame-ancestors 'none'` on the API; audit log for security-relevant actions; HTTPS in production.

## 5. Database schema

UUIDv7 primary keys (time-ordered, app-assigned), `timestamptz` UTC, `created_at`/`updated_at`,
optimistic-locking `version`, soft delete via `deleted_at` where history matters. Migrations are
Flyway SQL files in `backend/src/main/resources/db/migration`.

### Phase 1 (implemented, `V1__foundation.sql`)

| Table | Key columns | Notes |
|---|---|---|
| `users` | email (lower-case), password_hash, display_name, avatar_url, email_verified_at, status, deleted_at | unique email among non-deleted |
| `refresh_tokens` | user_id, family_id, token_hash, expires_at, session_started_at, revoked_at/reason, replaced_by_id, user_agent, ip | unique hash; indexes on family and active-by-user |
| `user_tokens` | user_id, purpose (EMAIL_VERIFICATION, PASSWORD_RESET), token_hash, expires_at, used_at | single use |
| `organizations` | name, slug, plan, deleted_at | unique slug among non-deleted |
| `organization_members` | organization_id, user_id, role | unique (org, user); single OWNER per org |
| `organization_invitations` | organization_id, email, role, token_hash, invited_by, expires_at, accepted_at, revoked_at | one open invitation per (org, email) |
| `audit_logs` | organization_id, actor_user_id, action, target_type/id, metadata jsonb, ip, user_agent, created_at | index (org, created_at desc, id desc) for keyset paging |

### Planned (later phases)

| Table | Phase | Purpose |
|---|---|---|
| `teams`, `team_members` | 3 | Agent groups and routing targets |
| `websites`, `website_domains`, `website_configurations` | 3–4 | Per-site widget settings, allowed origins, business hours |
| `visitors`, `contacts` | 4 | Anonymous visitor sessions; identified people |
| `conversations` | 2 | type (DIRECT, GROUP, SUPPORT), organization_id (null for personal DMs), website_id, status, priority, last_message_at |
| `conversation_participants` | 2 | user or visitor, role, last_read_message_id, muted, archived, pinned |
| `messages` | 2 | conversation_id, sender, client_message_id (idempotency, unique per sender), body, reply_to_id, forwarded_from_id, edited_at, deleted_at |
| `message_attachments` | 2 | object key, mime type, size, dimensions/duration |
| `message_reactions` | 5 | unique (message, user, emoji) |
| `message_read_receipts` | 2 | delivered_at, read_at per participant |
| `conversation_assignments`, `conversation_tags`, `internal_notes` | 3 | Support workflow |
| `notifications`, `notification_preferences` | 5 | In-app/browser/email |

Messages are paged by keyset `(created_at, id)` — the same cursor format the audit log already uses.

## 6. Real-time design (Phase 2)

STOMP over WebSocket at `/ws`. The CONNECT frame carries the access token (or a visitor token);
a channel interceptor authenticates it and re-checks access for **every SUBSCRIBE and SEND**
(`/topic/conversations.{id}` only if the caller participates).

Send flow: authenticate → check participation → validate payload → insert message with
`client_message_id` (a retry with the same id returns the existing message) → commit → publish to
the conversation topic → update delivery/read receipts. With several backend instances the simple
broker is replaced by a RabbitMQ STOMP relay, so a message published on one instance reaches
subscribers on all of them. Presence and typing state live in Redis with short TTLs.

## 7. Frontend

- `apps/web`: Next.js 16 App Router, TypeScript, Tailwind CSS 4, shadcn/ui-style components
  (Radix-free hand-built primitives in `src/components/ui`), Zustand for client state (session,
  UI), TanStack Query for server state.
- API client (`src/lib/api`): attaches the in-memory access token, refreshes it once on 401
  (one refresh at a time across tabs, via the Web Locks API), and turns problem details into typed
  `ApiError`s.
- In development `/api/*` is proxied to the backend so the refresh cookie is same-origin.
- Route protection on the client is a convenience; the backend authorizes every call.

## 8. Roadmap

| Phase | Scope | Status |
|---|---|---|
| 1 Foundation | Repo, backend modules, Flyway, Redis, auth (register, login, refresh rotation, logout, verification, reset, sessions), organizations, members, invitations, audit log, web app shell and auth/org screens, Docker | **in progress** |
| 2 Core messenger | Conversations, DMs, groups, STOMP, typing, presence, receipts, history, attachments | |
| 3 Business dashboard | Websites, agents, teams, assignment, notes, tags, priorities, analytics overview | |
| 4 Widget | widget.js SDK, iframe app, visitor sessions, domain validation, customization | |
| 5 Advanced | Voice messages, reactions, forwarding, notifications, analytics, search | |
| 6 Production | Security review, performance, tests, monitoring, deployment docs | |
