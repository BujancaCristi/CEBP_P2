# Walkthrough: what is implemented (Patric, Trading slice)

Status: all four vertical slices (Patric, Cristi, Paul, Cezar) are integrated and running in Docker Compose. Read with `Work_Split.pdf` and `docs/concurrency-analysis.md`.

## 1. The big picture

```
 browser (web-client/features/trading)
    |  REST + STOMP
    v
 S1 trading API ---- POST /api/orders ----> reserve cash/shares, save PENDING, 202
    |                                          |
    |                                          v  Kafka exchange.order-commands (key = symbol)
    |                                  OrderCommandConsumer (1 thread per partition)
    |                                          v
    |                                    MatchingEngine -- one PostgreSQL transaction -->
    |                                      orders, trades, ledger, stocks.value, event_outbox
    |
    +-- POST /api/offers/{id}/buy ---> one conditional UPDATE, synchronous, 200 or 409
```

All four slices are now integrated: Patric's trading & matching engine, Cezar's platform (JWT auth, account ledger, transactional outbox relay, demo seed), Paul's ops/realtime (bot settings, incidents, STOMP `/ws`, MCP server, market-maker bot), and Cristi's S2 insights service + nightly report agent.

Real services are enabled by default (`VITE_MOCK_DATA=false`). For offline UI previews without backend data, set `VITE_MOCK_DATA=true` and rebuild `web-client`.

## 2. Backend, package by package (`s1-exchange/src/main/java/ro/upt/exchange/s1/`)

| Package | What it does |
|---|---|
| `domain/` | All JPA entities and repositories for the schema in `V100__exchange_schema.sql`, with `@Version`. Includes the native conditional updates (take offer, fill, reprice, ledger reservations). |
| `events/` | `EventEnvelope`, event type names and payload records. This is the Java side of `contracts/events/`. |
| `config/` | Topic names and six `NewTopic` beans, three partitions each. |
| `trading/api/` | `OrderController` (place, modify, cancel, mine), `OfferController` (list, buy), `BookController`, `TradeController`. |
| `trading/service/` | `OrderService` (validation, reservations, PENDING, publish command), `MatchingEngine` (price-time priority, partial fills, settlement), `OfferService` (buy flow and 409 logic), `BookService`, `PendingOrderSweeper` (re-sends commands for orders stuck PENDING), `TradingEvents` (outbox rows plus after-commit pushes). |
| `trading/service/*OrderWrites` | `OrderWriteStrategy` with `SafeOrderWrites` and `UnsafeOrderWrites`. The mode comes from `exchange.concurrency-mode=SAFE\|UNSAFE`. |
| `trading/kafka/` | The matching consumer and its Kafka config. |
| `trading/error/` | RFC 9457 problem details with a `code`. |
| `platform/`, `ops/`, `realtime/` | Real implementations active in `demo`/production: `AccountLedgerImpl`, `JpaEventOutbox` + `OutboxRelay`, `JwtSecurityConfig`, `OpsIncidentService`, `BotSettingsController`, `IncidentController`, `TradeMonitor`, `StompLivePublisher`, and `StompAuthChannelInterceptor`. Stubs (`StubAccountLedger`, `StubSecurityConfig`) remain scoped to `@Profile({"local", "test"})` for Testcontainers concurrency suites. |

## 3. The three concurrency cases

| Case | SAFE | UNSAFE | Last result (200 rounds) |
|---|---|---|---|
| 1. Two buyers, one offer | Conditional UPDATE on `remaining_qty`, row lock | Read, check in Java, write computed value | SAFE 0, UNSAFE 200 |
| 2. Price changed mid-purchase | Same UPDATE filters on `version = seenVersion`, answers 409 `PRICE_CHANGED` | Ignores version and max price | SAFE 0, UNSAFE 200 |
| 3. 70 + 50 wanted, 100 available | Kafka key = symbol, one matcher per stock | Key = order id, parallel matchers | SAFE 0, UNSAFE 137 |
| Extra: two S1 instances | Row lock lives in PostgreSQL | An in-memory lock hides the bug in one JVM, fails with two | SAFE 0 of 50, UNSAFE 50 of 50 |

Details and SQL are in `docs/concurrency-analysis.md`.

## 4. HTTP behaviour worth knowing

- `POST /api/orders`, `PATCH` and `DELETE` are asynchronous and return 202.
- `POST /api/offers/{id}/buy` is synchronous. A 409 body carries `reason` and the current `offer`.
- Invalid or rejected orders return 422 with the stored REJECTED order.
- MARKET orders are immediate-or-cancel. Prices must match the stock's tick size.
- Swagger UI is at `/swagger-ui.html` and the spec at `/v3/api-docs`.

## 5. Web client (`web-client/src/features/trading/`)

A stock page with a live order book, an offers list with Buy, a confirm dialog on 409
(`PRICE_CHANGED`: "Price changed to 12.00, confirm?"; `NO_LONGER_AVAILABLE`: refresh), and an order
form. It uses Mantine, TanStack Query and STOMP only. Everything from other slices goes through
`integration.ts`: `useAuth`, `useStomp` (Cezar) and `PriceChart` (Cristi). Other features import
this folder only through `index.ts`.

## 6. Contracts

- `contracts/s1/trading.yaml`: orders, offers, book, my orders, my trades.
- `contracts/events/`: envelope, six topic schemas and one example per event type.

## 7. Tests

| Suite | Result |
|---|---|
| `TradingUnitTest` (`mvn test`) | unit tests |
| `TradingFlowIT` (6, includes the Swagger check) | passed on 16 Nov |
| `BuyOfferIT` (4) | passed |
| `SafeConcurrencyIT` / `UnsafeConcurrencyIT` (3 + 3, 200 rounds) | passed |
| `TwoInstancesIT` (2) | passed on 16 Nov (an older saved report showed 2 errors, now fixed) |

Run them with `mvn -Pit verify` from `s1-exchange/` using JDK 21 or newer. Docker is needed.

## 8. Integration status

All four vertical slices from `Work_Split.pdf` are merged and wired together:
- `web-client/` builds with Vite + TypeScript + Mantine + generated OpenAPI types (`npm run generate:api`) and connects to real S1/S2/STOMP services via nginx.
- All 10 containers in `docker-compose.yml` define healthchecks and DB credential isolation (`S1_DB_*` only in S1, `S2_DB_*` only in S2, none in `mcp-server` or `market-maker`).
- Unit tests cover S1 (`trading`, `platform`, `ops`, `realtime`), S2 (`CountingToolCallback`, `ReportAgent`), `mcp-server`, `market-maker`, and `web-client`. Testcontainers integration suites (`mvn -Pit verify`) verify S1 concurrency cases 1–3 (SAFE/UNSAFE + two instances) and S2 projection/REST.

## 9. Cristi's slice (Insights + AI), implemented 16 Nov 2026 as a starting point

Built on Patric's branch so Cristi has a running base; Cristi owns these folders from here on.

| Piece | Where | State |
|---|---|---|
| S2 service (Kafka consumers, read model, REST, JWT + API key) | `s2-insights/` | compiles, `ProjectionIT` passes (Testcontainers) |
| Nightly report agent (Spring AI + Gemini + MCP client, 15-call budget, failure email) | `s2-insights/.../agent/` | compiles; not run against a real key or MCP server |
| Replay from offset 0 | `s2-insights/scripts/replay.sh` | written, untested against compose |
| Contract | `contracts/s2-openapi.yaml` | written |
| React: `PriceChart`, `MarketMovers`, Statistics, Admin > Reports | `web-client/src/features/insights/` | written, not compiled (no Vite project yet) |
| Load generator | `infra/load/load_day.py` | syntax-checked only |

Decisions taken: cash P&L for the bot, OHLC from trades only, day boundary `INSIGHTS_ZONE`
(default Europe/Bucharest), failure email through the MCP `send_report` tool.
