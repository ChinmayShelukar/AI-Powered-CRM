# CortexCRM

A full-stack AI-powered CRM application. Contacts, deals, activities, and a real-time notification system — all queryable in plain English through an embedded Claude AI assistant.

---

## Tech Stack

**Backend** — Java 21 · Spring Boot 3.5 · Spring Security (JWT + RBAC) · Spring Data JPA · Flyway · Redis · SSE

**Frontend** — React 19 · Vite · TypeScript · Tailwind CSS v3 · shadcn/ui · TanStack Query · Zustand · @dnd-kit

**Database** — PostgreSQL 16 · Redis 7

**AI** — any OpenAI-compatible LLM (live demo: Groq `openai/gpt-oss-120b`, free) or Anthropic Claude (`claude-haiku-5-5`) — NL-to-SQL, contact summaries, email drafts

**Live demo** — https://ai-powered-crm-blond.vercel.app (click **Create an account**, or use a demo account below). Backend sleeps when idle; first load can take ~1–2 min. Deploy guide: [DEPLOY.md](DEPLOY.md).

---

## Features

- **JWT authentication** with three roles: ADMIN · MANAGER · SALES_REP
- **Contacts** — full CRUD with status tracking and rep assignment
- **Deals** — Kanban board with drag-and-drop stage progression
- **Activities** — day-grouped feed (calls, emails, meetings, notes)
- **Real-time notifications** via Server-Sent Events (deal stage changes, new activities, contact assignments)
- **AI Assistant** — ask questions in plain English; Claude generates and executes SQL, returns a data table or a conversational reply
- **AI contact tools** — 3-sentence lead summary and follow-up email draft per contact
- **Audit log** — every create/update/delete recorded with before/after JSON snapshots (ADMIN + MANAGER)
- **Row-level access control** — sales reps see only their own records

---

## Local Setup

### Prerequisites

| Tool | Version |
|---|---|
| JDK | 21+ |
| Docker Desktop | any recent |
| Node.js | 18+ |

### 1. Start the database and cache

```bash
cd cortex-backend
docker compose up -d
```

This starts PostgreSQL 16 on port `5432` and Redis 7 on port `6379`.

### 2. Start the backend

```bash
# Windows (PowerShell) — use env var, not -D flag
cd cortex-backend
$env:SPRING_PROFILES_ACTIVE="local"
.\mvnw spring-boot:run

# macOS / Linux
cd cortex-backend
SPRING_PROFILES_ACTIVE=local ./mvnw spring-boot:run
```

The `local` profile loads `application-local.yml` (gitignored) if present. Minimum: export `JWT_SECRET` (`openssl rand -hex 32`). For AI, put the `CLAUDE_API_*` variables from [DEPLOY.md](DEPLOY.md) in `cortex-backend/.env.local` (gitignored) and load them with `set -a; . ./.env.local; set +a` before starting.

Flyway runs all 9 database migrations automatically on first boot (V9 seeds demo data). The server starts on **http://localhost:8080**.

AI needs both an API key and Redis. Without either, the rest of the app works and AI endpoints return `503`.

> If your shell exports `VITE_API_URL` for another project, unset it before `pnpm dev` — Vite reads shell env.

### 3. Start the frontend

```bash
cd cortex-frontend
npm install
npm run dev
```

Opens on **http://localhost:5173**.

### 4. Seed demo data

Demo data (4 users, 8 contacts, deals, activities) is seeded automatically by migration `V9__seed_demo_data.sql`.
`cortex-frontend/scripts/seed-demo.ps1` (PowerShell) adds more via the API if wanted.

### Accounts

Anyone can sign up from the login page (**Create an account**) — new accounts are `SALES_REP` and see only their own records.

| Email | Password | Role |
|---|---|---|
| admin@cortex.com | password123 | ADMIN |
| rep@cortex.com | password123 | SALES_REP |

---

## Architecture

```
cortex-frontend (React + Vite)        :5173
        │  REST + SSE (Axios / EventSource)
cortex-backend (Spring Boot)          :8080
        │                    │
   PostgreSQL :5432      Redis :6379
                              │
                      AI conversation memory
                      (per-user, 1h TTL)
        │
   Anthropic Claude API
   (NL→SQL · summaries · emails)
```

### Backend package layout

```
com.cortexcrm
├── controller/     REST endpoints (Auth, User, Contact, Deal, Activity, Notification, Audit, AI)
├── service/        Business logic
├── entity/         JPA entities (User, Contact, Deal, Activity, AuditLog)
├── repository/     Spring Data JPA repositories
├── dto/            Request + Response records
├── security/       JwtFilter, JwtUtil, SecurityConfig, CurrentUserService
├── ai/             ClaudeClient, PromptBuilder, SqlGuard, AiMemoryService
├── sse/            SseEmitterRegistry, NotificationListener, HeartbeatScheduler
└── audit/          AuditEntityListener, AuditWriter
```

### Key design decisions

- **Stateless JWT** — no sessions; token in `Authorization: Bearer` header (or `?token=` query param for SSE, since `EventSource` cannot set headers)
- **Flyway migrations** — schema is version-controlled; `ddl-auto: validate` keeps Hibernate from touching the schema
- **AuditLog written via JdbcTemplate**, not JPA — avoids flush-during-flush errors inside `@EntityListeners`
- **AI memory in Redis** — per-user conversation thread capped at 10 messages, 1h TTL; gives Claude context for follow-up questions
- **SqlGuard + scoping** — SELECT-only, single statement, whitelisted tables, blocks `password_hash` / `pg_*` / catalog / SQL-string functions; AI SQL then runs inside a read-only transaction with a 5 s timeout, wrapped in CTEs that hide `password_hash` and limit sales reps to their own rows

---

## Environment Variables

| Variable | Service | Required | Notes |
|---|---|---|---|
| `JWT_SECRET` | Backend | Yes | No default; `openssl rand -hex 32` |
| `CLAUDE_API_KEY` | Backend | For AI features | Groq or Anthropic key; AI endpoints return 503 without it |
| `CLAUDE_API_PROVIDER` / `_BASE_URL` / `_MODEL` / `_REASONING_EFFORT` | Backend | For Groq | See [DEPLOY.md](DEPLOY.md); defaults target Anthropic |
| `SPRING_DATA_REDIS_*` | Backend | For AI features | Upstash in prod |
| `APP_CORS_ALLOWED_ORIGINS` | Backend | Production | Frontend origin(s), comma-separated |
| `VITE_API_URL` | Frontend | No | Defaults to `http://localhost:8080` |

---

## API Reference (summary)

| Method | Path | Auth |
|---|---|---|
| POST | `/api/auth/register` | Public |
| POST | `/api/auth/login` | Public |
| GET/POST/PUT/DELETE | `/api/contacts` | Authenticated |
| GET/POST/PUT/DELETE | `/api/deals` | Authenticated |
| PUT | `/api/deals/{id}/stage` | Authenticated |
| GET/POST/PUT/DELETE | `/api/activities` | Authenticated |
| GET | `/api/notifications/stream` | Authenticated (SSE) |
| POST | `/api/ai/query` | Authenticated |
| POST | `/api/ai/summarize/{contactId}` | Authenticated |
| POST | `/api/ai/draft-email/{contactId}` | Authenticated |
| GET | `/api/audit` | ADMIN + MANAGER |
| GET/PUT | `/api/users` | ADMIN |

---

## Known Issues

- SSE registry is in-memory — works for a single server instance. Multi-instance deployment requires Redis Pub/Sub for fan-out.
- Audit UPDATE rows capture post-update state in both `old_value` and `new_value` columns. A full before/after diff would require a pre-update snapshot (deferred to v2).

---

## Screenshots

### Login
![Login](screenshots/login.png)

### Dashboard
![Dashboard](screenshots/dashboard.png)

### Contacts
![Contacts](screenshots/contacts.png)

### Deal Pipeline
![Deal Pipeline — Prospect to Negotiation](screenshots/pipeline-1.png)
![Deal Pipeline — Proposal to Won](screenshots/pipeline-2.png)

### Real-time Notifications
![Real-time Notifications](screenshots/notifications.png)

### Activities
![Activities](screenshots/activities.png)

### AI Assistant
![AI Assistant](screenshots/ai-assistant.png)
![AI Assistant — NL to SQL Query](screenshots/ai-query.png)

### Audit Log
![Audit Log](screenshots/audit-log.png)
