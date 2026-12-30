# Deploying CortexCRM live — 100% free

Live: frontend https://ai-powered-crm-blond.vercel.app · backend https://cortex-backend-3mok.onrender.com

| Layer | Service | Free tier (checked 2026-12) |
|-------|---------|-----------------------------|
| Database | **Neon** Postgres | free plan, storage + compute-hour caps; scales to zero when idle |
| Cache / AI memory + rate limit | **Upstash** Redis | 500K commands/month, 250 MB, 1 DB |
| Backend | **Render** Web Service (Docker) | 750 instance-hours/month, sleeps after 15 min idle (~1–2 min cold start) |
| Frontend | **Vercel** static | Hobby plan |
| AI | **Groq** (OpenAI-compatible) | free key; `openai/gpt-oss-120b` ≈ 10 req/min, ~100 req/day |

Render + Vercel auto-deploy from `main` on GitHub.

> Redis is **required for AI** (rate limiter + chat memory). Without it, core CRM + analytics still work
> and AI endpoints return `503`. Without `CLAUDE_API_KEY` AI endpoints also return `503`.

---

## 1. Database — Neon
1. neon.tech → sign up → **Create project**.
2. Copy the connection string `postgresql://<user>:<pass>@<host>.neon.tech/<db>?sslmode=require`.
3. On Render set it as JDBC: `jdbc:postgresql://<host>.neon.tech/<db>?sslmode=require` plus `DB_USER` / `DB_PASSWORD`.
   Flyway creates all tables and demo data (V9) on first boot.

## 2. Redis — Upstash
1. console.upstash.com → **Create Database** (Redis, region near your Render region).
2. From the database page copy **Endpoint** (host), **Port**, **Password**. TLS is on.

## 3. AI key — Groq
1. console.groq.com/keys → **Create API Key**. Paste it straight into Render (step 4) — never into chat or git.

## 4. Backend — Render
1. render.com → **New → Web Service** → connect the repo. Root directory `cortex-backend`, Runtime **Docker**, Instance **Free**.
2. Environment variables:
   ```
   SPRING_DATASOURCE_URL         = jdbc:postgresql://<host>.neon.tech/<db>?sslmode=require
   DB_USER                       = <neon user>
   DB_PASSWORD                   = <neon password>
   JWT_SECRET                    = <openssl rand -hex 32>
   APP_CORS_ALLOWED_ORIGINS      = https://<your-app>.vercel.app
   SPRING_DATA_REDIS_HOST        = <upstash endpoint>
   SPRING_DATA_REDIS_PORT        = <upstash port>
   SPRING_DATA_REDIS_PASSWORD    = <upstash password>
   SPRING_DATA_REDIS_SSL_ENABLED = true
   CLAUDE_API_KEY                = <groq key>
   CLAUDE_API_PROVIDER           = openai
   CLAUDE_API_BASE_URL           = https://api.groq.com/openai
   CLAUDE_API_MODEL              = openai/gpt-oss-120b
   CLAUDE_API_REASONING_EFFORT   = low
   ```
   Anthropic instead (paid): set only `CLAUDE_API_KEY`; defaults are provider `anthropic`, model `claude-haiku-5-5`.
3. Deploy. Logs should show `Successfully ... migrations` and `Started CortexBackendApplication`.

## 5. Frontend — Vercel
1. vercel.com → **Add New → Project** → import repo. Root `cortex-frontend`, preset **Vite**, output `dist`.
2. Env: `VITE_API_URL = https://<service>.onrender.com` (build-time — redeploy after changing).

## 6. Smoke test
Open the Vercel URL → **Create an account** → add a contact → **AI Assistant** → "How many contacts do I have?".

## GitHub Actions (scheduled workflows)
Settings → Secrets and variables → Actions:
- **Variables**: `PRODUCTION_URL` (Vercel URL), `PRODUCTION_API_URL` (Render URL)
- **Secrets**: `SYNTHETIC_EMAIL`, `SYNTHETIC_PASSWORD` (a real account on the live site); optional `SLACK_MONITORING_WEBHOOK`, `SEMGREP_APP_TOKEN`

Without the variables the synthetic probe fails with `Invalid URL`.
**Cost note:** the probe runs every 5 min, which keeps Render and Neon awake 24/7 (~744 of Render's 750 free hours,
and continuous Neon compute). Lower the cron in `.github/workflows/synthetic-monitoring.yml` (e.g. hourly) if you
want the free tiers to last.

## Known limits
- Render free sleeps after 15 min idle; first request takes ~1–2 min.
- Groq free quota is small (~100 AI requests/day on gpt-oss-120b); the app also caps each user at 10 AI requests/min.
  Over quota → `429` "AI provider rate limit reached".
- Upstash 500K commands/month; each AI question uses a handful of Redis commands.
- SSE notifications are in-memory → single instance only.
- Demo seed dates are relative to the first migration run, so demo data ages over time.
