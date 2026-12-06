# OpenAPI Mocks (Prism + Redocly)

Allows frontend and service development against the frozen OpenAPI contracts without running S1 or S2.

## Usage

From the repository root:

```bash
# 1. Join the three S1 specs (platform.yaml + trading.yaml + ops.yaml)
./infra/mocks/join-s1.sh
# (or on Windows PowerShell:)
npx --yes @redocly/cli join --prefix-components-with-info-prop title contracts/s1/platform.yaml contracts/s1/trading.yaml contracts/s1/ops.yaml -o infra/mocks/s1-combined.yaml

# 2. Start Prism mock servers (S1 on :8081, S2 on :8082)
docker compose -f infra/mocks/docker-compose.mocks.yml up
```

Sample Kafka event payloads live in `contracts/events/examples/`.
