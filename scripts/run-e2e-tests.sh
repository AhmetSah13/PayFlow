#!/usr/bin/env bash
# Runs the REST Assured end-to-end suite (module e2e-tests) against the running Compose stack.
# Gateway port, Keycloak port and the demo passwords are read from .env and passed as environment variables;
# nothing is written anywhere. Preconditions: `docker compose up -d` and the demo merchants onboarded
# (scripts/verify-phase2.sh does this once). Creates new synthetic payments/refunds only.
# Usage: bash scripts/run-e2e-tests.sh [extra Maven arguments, e.g. -Dtest=PaymentFlowE2ETest#declined*]
set -euo pipefail

cd "$(dirname "$0")/.."
set -a
# shellcheck disable=SC1091
source .env
set +a

export PAYFLOW_GATEWAY_URL="http://localhost:${GATEWAY_HOST_PORT:-8080}"
export PAYFLOW_TOKEN_URL="http://localhost:${KEYCLOAK_HOST_PORT:-8180}/realms/payflow/protocol/openid-connect/token"

./mvnw -B -ntp -pl e2e-tests -Pe2e verify "$@"
