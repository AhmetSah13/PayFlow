#!/usr/bin/env bash
# Phase 1 smoke test: health, Eureka registration, gateway routing and JWT authorization.
# Requires a running stack (docker compose up -d --build) and a populated .env file.
set -uo pipefail

cd "$(dirname "$0")/.."
if [[ ! -f .env ]]; then
    echo "Missing .env (copy .env.example and set values)" >&2
    exit 2
fi
set -a
# shellcheck disable=SC1091
source .env
set +a

GATEWAY="http://localhost:${GATEWAY_HOST_PORT:-8080}"
KEYCLOAK="http://localhost:${KEYCLOAK_HOST_PORT:-8180}"
EUREKA="http://localhost:${EUREKA_HOST_PORT:-8761}"
TOKEN_URL="${KEYCLOAK}/realms/payflow/protocol/openid-connect/token"
failures=0

check() {
    local description="$1" expected="$2" actual="$3"
    if [[ "$expected" == "$actual" ]]; then
        echo "PASS  ${description} (HTTP ${actual})"
    else
        echo "FAIL  ${description} (expected ${expected}, got ${actual})"
        failures=$((failures + 1))
    fi
}

status_of() {
    curl -s -o /dev/null -w '%{http_code}' "$@"
}

token_for() {
    curl -s -X POST "$TOKEN_URL" \
        --data-urlencode grant_type=password \
        --data-urlencode client_id=payflow-dev-cli \
        --data-urlencode "username=$1" \
        --data-urlencode "password=$2" \
        | sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p'
}

echo "== Health"
check "gateway readiness (/readyz; actuator is on the internal management port)" 200 "$(status_of "${GATEWAY}/readyz")"
check "gateway does not expose actuator on the published port" 404 "$(status_of "${GATEWAY}/actuator/prometheus")"
check "eureka health" 200 "$(status_of "${EUREKA}/actuator/health")"

echo "== Eureka registrations"
registered=$(curl -s -H 'Accept: application/json' "${EUREKA}/eureka/apps" | grep -o '"app":"[A-Z-]*"' | sort -u)
echo "$registered"
for app in API-GATEWAY MERCHANT-SERVICE PAYMENT-SERVICE LEDGER-SERVICE WEBHOOK-SERVICE; do
    if grep -q "\"${app}\"" <<<"$registered"; then echo "PASS  ${app} registered"; else echo "FAIL  ${app} not registered"; failures=$((failures + 1)); fi
done

echo "== Tokens"
admin_token=$(token_for admin.demo "${PAYFLOW_DEMO_ADMIN_PASSWORD}")
merchant_token=$(token_for merchant.demo "${PAYFLOW_DEMO_MERCHANT_PASSWORD}")
[[ -n "$admin_token" ]] && echo "PASS  admin token issued" || { echo "FAIL  admin token"; failures=$((failures + 1)); }
[[ -n "$merchant_token" ]] && echo "PASS  merchant token issued" || { echo "FAIL  merchant token"; failures=$((failures + 1)); }

echo "== Gateway routing and authorization"
whoami="${GATEWAY}/api/v1/diagnostics/whoami"
admin_only="${GATEWAY}/api/v1/diagnostics/admin"
check "no token -> 401" 401 "$(status_of "$whoami")"
check "malformed token -> 401" 401 "$(status_of -H 'Authorization: Bearer not-a-jwt' "$whoami")"
check "merchant whoami -> 200" 200 "$(status_of -H "Authorization: Bearer ${merchant_token}" "$whoami")"
check "merchant on admin endpoint -> 403" 403 "$(status_of -H "Authorization: Bearer ${merchant_token}" "$admin_only")"
check "admin on admin endpoint -> 200" 200 "$(status_of -H "Authorization: Bearer ${admin_token}" "$admin_only")"
check "unrouted path -> 401 without token" 401 "$(status_of "${GATEWAY}/internal/anything")"
echo "whoami response: $(curl -s -H "Authorization: Bearer ${merchant_token}" "$whoami")"

echo
if [[ $failures -eq 0 ]]; then echo "All checks passed."; else echo "${failures} check(s) failed."; fi
exit "$failures"
