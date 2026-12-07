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

Requirements: a Linux server with Docker and the Compose plugin, a domain you control.

1. **DNS.** Create an `A` record for the API host (e.g. `api.messagi.example`) pointing to the VPS.
   Serve the web app from a host on the same domain (e.g. `app.messagi.example`) so the sign-in
   cookie stays first-party.
2. **Firewall.** Open `80/tcp`, `443/tcp+udp` (HTTPS), `3478/tcp+udp` and `49160-49200/udp` (calls).
3. **Configure.**
   ```bash
   git clone https://github.com/OussamaElkamell/messagi-backend.git && cd messagi-backend
   cp .env.example .env && nano .env      # every value is documented in the file
   ```
4. **Start.**
   ```bash
   docker compose up -d --build
   docker compose logs -f backend          # wait for "Started MessengerApplication"
   curl https://api.messagi.example/actuator/health
   ```
   Flyway creates and migrates the database on startup. Caddy obtains the HTTPS certificate.
5. **Update** after pushing changes: `git pull && docker compose up -d --build backend`.

Data lives in Docker volumes: `postgres-data` (database), `uploads` (attachments), `redis-data`.
Back up the first two, e.g. `docker compose exec postgres pg_dump -U messagi messagi > backup.sql`.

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
