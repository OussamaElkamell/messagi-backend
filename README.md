# Messagi — API

Spring Boot backend of Messagi: accounts and sessions, organizations and roles, real-time
messaging (WebSocket/STOMP), attachments, 1-to-1 voice and video calls (WebRTC signalling and
TURN credentials), email through Brevo.

The web app is a separate repository ([messagi-frontend](https://github.com/OussamaElkamell/messagi-frontend)),
deployed on Cloudflare. It talks to this API at `https://<API_DOMAIN>`.

- Architecture, security model and schema: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- API reference (development): <http://localhost:8080/swagger-ui.html>

## Stack

Java 17 · Spring Boot 4 · Spring Modulith · PostgreSQL · Redis · Flyway · Caddy · coturn

## Deploy on a VPS

Requirements: a Linux server with Docker and the Compose plugin, and a host name
pointing to it: a domain you control, or the free one your provider assigns (e.g. `vps-xxxx.vps.ovh.net`).

1. **Host name.** With your own domain, create an `A` record (e.g. `api.messagi.example`) pointing to
   the VPS. Without one, use the provider's host name as `API_DOMAIN`; there is nothing to set up.
   The web app can be on any domain (e.g. `*.workers.dev`): it relays sign-in requests, so the
   session cookie stays first-party.
2. **Firewall.** Open `80/tcp`, `443/tcp+udp` (HTTPS), `3478/tcp+udp` and `49160-49200/udp` (calls).
3. **Configure.**
   ```bash
   git clone https://github.com/OussamaElkamell/messagi-backend.git && cd messagi-backend
   cp .env.example .env && nano .env      # every value is documented in the file
   ```
4. **Start** (the first time, or let the CI/CD pipeline do it).
   ```bash
   docker compose up -d --build
   docker compose logs -f backend          # wait for "Started MessengerApplication"
   curl https://api.messagi.example/actuator/health
   ```
   Flyway creates and migrates the database on startup. Caddy obtains the HTTPS certificate.
5. **Updates** deploy automatically from GitHub Actions once [CI/CD](#cicd) is set up. By hand:
   `git pull && docker compose up -d --build backend`.

Data lives in Docker volumes: `postgres-data` (database), `uploads` (attachments), `redis-data`.
Back up the first two, e.g. `docker compose exec postgres pg_dump -U messagi messagi > backup.sql`.

## CI/CD

[`.github/workflows/ci-cd.yml`](.github/workflows/ci-cd.yml) runs on GitHub Actions:

| When | What |
|---|---|
| Every push and pull request | Full test suite against PostgreSQL and Redis |
| Push to `main`, tests green | Docker image built and published to `ghcr.io/oussamaelkamell/messagi-backend` (tags: commit SHA and `latest`) |
| Then | Deploy to the VPS over SSH: pull that image, restart, wait for it to be healthy, roll back to the previous version if not, then check `https://API_DOMAIN/actuator/health` |

Deploys run one at a time. Database migrations run automatically when the new version starts.

### One-time setup

1. **On the VPS**, as the user GitHub will connect as (must be allowed to run `docker`):
   ```bash
   git clone https://github.com/OussamaElkamell/messagi-backend.git ~/messagi-backend
   cd ~/messagi-backend && cp .env.example .env && nano .env
   ssh-keygen -t ed25519 -N "" -f ~/.ssh/messagi_deploy -C "github-deploy"
   cat ~/.ssh/messagi_deploy.pub >> ~/.ssh/authorized_keys
   cat ~/.ssh/messagi_deploy          # → secret VPS_SSH_KEY (then delete this file)
   ```
   For `VPS_KNOWN_HOSTS`, run `ssh-keyscan <VPS_HOST>` **from your own computer**, using exactly
   the value you put in `VPS_HOST`, and check its fingerprint against the one the server reports
   (`ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` on the VPS).
   If the repository is private, the VPS also needs read access to pull it: add a
   [deploy key](https://docs.github.com/en/authentication/connecting-to-github-with-ssh/managing-deploy-keys)
   and clone with the `git@github.com:` URL instead.
2. **In GitHub** → Settings → Secrets and variables → Actions:
   - Secrets: `VPS_HOST` (IP or host name), `VPS_USER`, `VPS_SSH_KEY` (the private key above),
     `VPS_KNOWN_HOSTS` (the `ssh-keyscan` output; recommended, pins the server's identity).
   - Variables: `API_DOMAIN` (e.g. `api.messagi.example`; deploys are skipped until it is set),
     optionally `DEPLOY_PATH` (default `messagi-backend`, relative to the user's home) and `VPS_PORT` (default 22).
3. Optional: Settings → Environments → `production` → add required reviewers to approve each deploy.

The workflow signs the VPS in to the registry with a short-lived token for each deploy, so the
image can stay private. To deploy by hand instead: `./deploy/deploy.sh <tag>` on the VPS (needs a
`docker login ghcr.io` with a token that can read packages, or `docker compose up -d --build` to
build from source).

Never edit tracked files on the VPS: each deploy resets the clone to the deployed commit
(`.env` and the data volumes are untouched).

## Run locally

Requirements: JDK 17+, PostgreSQL 15+, Redis 6+.

```powershell
./scripts/setup-local.ps1 -PsqlPath "C:\path\to\psql.exe"   # writes .env, creates the databases
./mvnw spring-boot:run                                         # http://localhost:8080
```

Without `BREVO_API_KEY` (or `SPRING_MAIL_HOST`), emails are printed in the console.
Run the web app from the frontend repository with `API_PROXY_TARGET=http://localhost:8080`.

## Tests

```powershell
./mvnw test   # unit, module-boundary and integration tests (database messagi_test, Redis db 1)
```

The integration tests wipe and re-migrate `messagi_test` on every run.

## Database migrations

`src/main/resources/db/migration/V<n>__<description>.sql`, applied at startup. Never edit a
migration that already ran on a shared environment. Hibernate only validates the schema.

## Production notes

- Keep `AUTH_COOKIE_SECURE=true` (set by docker-compose) and a strong `JWT_SECRET`.
- `WEB_APP_URL` must be exactly the web app's origin: it is the only origin allowed by CORS,
  the WebSocket endpoint and the refresh-cookie checks.
- Run a single backend instance with local attachment storage; for several instances switch to
  S3-compatible storage (`STORAGE_PROVIDER=s3`).
