#!/usr/bin/env bash
# Joins the three S1 OpenAPI 3.1 contract files into infra/mocks/s1-combined.yaml for Prism.
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

npx --yes @redocly/cli join --prefix-components-with-info-prop title \
  "$REPO_ROOT/contracts/s1/platform.yaml" \
  "$REPO_ROOT/contracts/s1/trading.yaml" \
  "$REPO_ROOT/contracts/s1/ops.yaml" \
  -o "$SCRIPT_DIR/s1-combined.yaml"
echo "Wrote $SCRIPT_DIR/s1-combined.yaml"
