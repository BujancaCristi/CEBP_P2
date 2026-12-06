# CEBP Stock Exchange

A simulated stock exchange: traders buy and sell through a React web app, a rule-based market maker
always quotes a bid and an ask, every change is streamed through Kafka to a statistics server, and a
nightly AI agent reviews the day through MCP tools and emails a report. See `Application_Description.pdf`.

| Component | Folder | Port |
|---|---|---|
| S1 – Exchange core (orders, matching, accounts, ops, WebSocket) | `s1-exchange/` | 8081 |
| S2 – Insights (Kafka read model, statistics, nightly report agent) | `s2-insights/` | 8082 |
| MCP server (5 read tools, 1 propose tool, `send_report`) | `mcp-server/` | 8083 |
| Web app (React, served by nginx) | `web-client/` | 80 |
| Market maker (headless bot) | `market-maker/` | – |
| PostgreSQL ×2, Kafka + Kafka UI, Mailpit | `docker-compose.yml` | 5432/5433, 9092/8090, 8025 |

## 1. Start

```bash
cp .env.example .env        # then set JWT_SECRET (32+ characters), SERVICE_API_KEY and LLM_API_KEY
docker compose up --build
```

Docker Desktop (or Docker Engine with the Compose plugin) is required; the first build takes a few minutes.
The demo data is created only on an **empty** database. After changing the seed, or to start the demo
day from scratch, reset the volumes: `docker compose down -v && docker compose up --build`.

| What | URL |
|---|---|
| Web app | http://localhost |
| Mailpit (report emails) | http://localhost:8025 |
| Kafka UI | http://localhost:8090 |
| S1 Swagger | http://localhost:8081/swagger-ui.html |
| S2 Swagger | http://localhost:8082/swagger-ui.html |
| MCP server (MCP Inspector, transport **SSE**) | http://localhost:8083/sse |

Seeded accounts (profile `demo`, set by Compose):

| Username | Password | Role | Starts with |
|---|---|---|---|
| `admin` | `admin-password` | ADMIN | 10 000 EUR |
| `trader`, `trader2`, `trader3` | `trader-password` | TRADER | 10 000 EUR + 1 000 shares of every stock |
| `market-maker` | `bot-password` | MARKET_MAKER | 2 000 000 EUR + 2 000 shares of every stock (cap 3 000) |

A newly registered user gets 10 000 EUR and no shares.

## 2. Choosing the LLM (nightly report)

The report agent talks to any **OpenAI-compatible** chat API that supports tool calling; the provider is
picked in `.env` only, no code change. The request goes to `LLM_BASE_URL` + `/chat/completions`.

| Provider | `LLM_BASE_URL` | `LLM_MODEL` (example) |
|---|---|---|
| Google Gemini (default, free tier) | `https://generativelanguage.googleapis.com/v1beta/openai` | `gemini-3.5-flash-lite` |
| OpenAI | `https://api.openai.com/v1` | `gpt-4.1-mini` |
| Anthropic (OpenAI-compatible endpoint) | `https://api.anthropic.com/v1` | `claude-haiku-5-5` |
| Groq | `https://api.groq.com/openai/v1` | a tool-calling model from your Groq console |
| OpenRouter | `https://openrouter.ai/api/v1` | any tool-calling model id |

Put the key in `LLM_API_KEY`. Only Gemini is the default; the
other rows are the providers' documented endpoints. After changing `.env`:
`docker compose up -d s2-insights`.

Without a working key, "Run report now" still answers, and a short "report failed" email with the
error lands in Mailpit.

## 3. Demo script

1. `docker compose up --build`. Within a minute the market maker quotes every stock: open
   http://localhost, log in as `trader`; the Market page shows live prices.
2. Open a stock, buy and sell (order form, or **Buy** on an offer). Watch the order book, *Portfolio*
   and *My orders* change. Buying an offer whose price just changed shows the "price changed, confirm?" dialog.
3. Kafka UI (http://localhost:8090): six topics with events flowing. *Statistics* in the web app shows S2's numbers.
4. Make a busy, volatile day so the report finds something (Python 3, standard library only):
   ```bash
   python infra/load/load_day.py --s1 http://localhost:8081 --minutes 10 --traders 4
   ```
   One stock trends up, one crashes (the market maker buys into the crash, nears its inventory cap and
   raises `BOT_INVENTORY_LIMIT`), stale offer purchases raise `CONCURRENCY_CONFLICT`.
5. Log in as `admin` → *Reports* → pick **today's** date → **Run report now**. The report appears on screen
   and in Mailpit. Click an **Apply** link in the email, check the pre-filled form under *Bot settings*,
   press Save; the market maker re-quotes with the new settings within seconds.
6. MCP Inspector: `npx @modelcontextprotocol/inspector`, transport **SSE**, URL `http://localhost:8083/sse`,
   then call e.g. `get_bot_configs`.
7. Concurrency tests (section 4) in SAFE and UNSAFE mode.

The report also runs by itself every night at 02:00 (Europe/Bucharest) for the previous day.

## 4. Tests

```bash
# unit tests, no Docker needed
cd s1-exchange && mvn test          # likewise in s2-insights, mcp-server, market-maker
# integration tests (Testcontainers: needs Docker running)
cd s1-exchange && mvn -Pit verify   # concurrency cases 1-3, SAFE and UNSAFE, plus the two-instance test
cd s2-insights && mvn -Pit verify   # projection + REST over real PostgreSQL/Kafka
```

The concurrency results and how each case is protected are in `docs/concurrency-analysis.md`.
S1 can also be started in UNSAFE mode with `EXCHANGE_CONCURRENCY_MODE=UNSAFE` in `.env`.

## 5. Operations notes

* Only S1 has `S1_DB_*` and only S2 has `S2_DB_*`; the MCP server, the agent and the bot have no database access.
* S1 raises incidents for rejected orders, missing cash/shares, offer conflicts, `PRICE_SPIKE` (a trade more than
  `PRICE_SPIKE_PCT`, default 5 %, from the price before it) and `BOT_INVENTORY_LIMIT`. Admins see them under *Incidents*.
* At midnight S1 rolls every stock's last price into `previous_close`, so "% change" is against yesterday.
* S2's read model can be rebuilt from Kafka: `s2-insights/scripts/replay.sh`.
* `VITE_MOCK_DATA=true` in `.env` builds the web app with built-in demo data instead of calling S1/S2
  (`docker compose up -d --build web-client`).

### 502 Bad Gateway

nginx could not reach S1 or S2. Check `docker compose ps`, `curl http://localhost:8081/actuator/health`,
`curl http://localhost:8082/actuator/health` and `docker compose logs --tail=100 web-client`. nginx routes
`/api/s1/*` → S1, `/api/s2/*` → S2, `/ws` → S1 WebSocket. More in `docs/platform-troubleshooting.md`.
