# Platform troubleshooting

## Docker daemon or Compose

Docker Engine with the Compose plugin (or Docker Desktop) is required.

If Docker reports that the daemon socket is missing, start Docker Desktop and enable WSL
integration for the current Linux distribution.

## A container is unhealthy

Inspect all 10 services:

```bash
docker compose ps
docker compose logs --tail=100 s1-exchange
docker compose logs --tail=100 s2-insights
docker compose logs --tail=100 mcp-server
docker compose logs --tail=100 web-client
```

Readiness probes:

```bash
curl http://localhost:8081/actuator/health/readiness
curl http://localhost:8082/actuator/health/readiness
curl http://localhost:8083/actuator/health/readiness
```

## 502 Bad Gateway

A 502 means nginx could not reach its S1 or S2 upstream. Common causes are:

* The upstream container is restarting.
* An upstream container exited.
* nginx has stale container routing after recreation.

Check direct upstreams before checking the browser route:

```bash
curl http://localhost:8081/actuator/health
curl http://localhost:8082/actuator/health
```

Then check nginx:

```bash
docker compose logs --tail=100 web-client
```

Recreate the web client if nginx itself needs to reload the dynamic DNS configuration:

```bash
docker compose up -d --build --force-recreate web-client
```

## S1 restarts or becomes unhealthy

Verify the exchange database and Kafka are healthy:

```bash
docker compose ps exchange-db kafka
docker compose logs --tail=100 exchange-db kafka s1-exchange
```

`JWT_SECRET` in `.env` must contain at least 32 characters.

## S2 restarts or report agent fails

S2 connects to `mcp-server` on `http://mcp-server:8083` (SSE transport `/sse`) and calls the
configured OpenAI-compatible LLM (`LLM_BASE_URL`, `LLM_MODEL`, `LLM_API_KEY`).

* Verify `mcp-server` is healthy and `SERVICE_API_KEY` matches between `s2-insights` and `mcp-server`.
* Without a valid `LLM_API_KEY`, `POST /api/agent/run` still responds and delivers a `"Report failed"` email to Mailpit (`http://localhost:8025`).

## 401 Unauthorized / 403 Forbidden

* `401 Unauthorized` means the JWT is missing, invalid, or expired; the web app redirects to `/login` (preserving query params such as report Apply links).
* `403 Forbidden` means the JWT is valid, but the account's role cannot perform the operation (e.g. a `TRADER` calling `/api/admin/**`).

Successful login returns a bearer token sent as:

```text
Authorization: Bearer <token>
```

## Real services vs. mock preview data

Real services are enabled by default (`VITE_MOCK_DATA=false`). To build the frontend with
built-in demo preview data (yellow `Demo data` badge) instead of calling S1/S2:

```env
VITE_MOCK_DATA=true
```

Rebuild the web client afterward:

```bash
docker compose up -d --build web-client
```
