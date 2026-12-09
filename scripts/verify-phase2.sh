#!/usr/bin/env bash
# Phase 2 smoke test against the running Compose stack, through the API gateway with real Keycloak tokens.
# Creates synthetic merchants/payments in the development databases (additive only; nothing is deleted).
# Temporarily stops merchant-service to verify the 503 behaviour, then starts it again.
set -uo pipefail

cd "$(dirname "$0")/.."
set -a
# shellcheck disable=SC1091
source .env
set +a

GATEWAY="http://localhost:${GATEWAY_HOST_PORT:-8080}"
TOKEN_URL="http://localhost:${KEYCLOAK_HOST_PORT:-8180}/realms/payflow/protocol/openid-connect/token"
RUN_ID="smoke-$(date +%s)"
failures=0

pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1"; failures=$((failures + 1)); }
expect() { # description expected actual
    if [[ "$2" == "$3" ]]; then pass "$1 ($3)"; else fail "$1 (expected $2, got $3)"; fi
}
field() { # json field-name -> first string or bare value
    sed -n "s/.*\"$2\":\"\{0,1\}\([^\",}]*\)\"\{0,1\}[,}].*/\1/p" <<<"$1" | head -1
}
token_for() {
    curl -s -X POST "$TOKEN_URL" --data-urlencode grant_type=password --data-urlencode client_id=payflow-dev-cli \
        --data-urlencode "username=$1" --data-urlencode "password=$2" | sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p'
}
subject_of() { # decode the JWT payload and read "sub"
    local payload; payload=$(cut -d. -f2 <<<"$1" | tr '_-' '/+')
    while (( ${#payload} % 4 )); do payload+="="; done
    base64 -d <<<"$payload" 2>/dev/null | sed -n 's/.*"sub":"\([^"]*\)".*/\1/p'
}
# call METHOD PATH TOKEN [BODY] [IDEMPOTENCY_KEY] -> sets STATUS, BODY, HEADERS
call() {
    local args=(-s -X "$1" -D /tmp/payflow-headers -o /tmp/payflow-body -w '%{http_code}' "${GATEWAY}$2")
    [[ -n "${3:-}" ]] && args+=(-H "Authorization: Bearer $3")
    [[ -n "${4:-}" ]] && args+=(-H "Content-Type: application/json" -d "$4")
    [[ -n "${5:-}" ]] && args+=(-H "Idempotency-Key: $5")
    STATUS=$(curl "${args[@]}")
    BODY=$(cat /tmp/payflow-body)
    HEADERS=$(cat /tmp/payflow-headers)
}

echo "== Tokens (admin.demo, merchant.demo, merchant2.demo)"
ADMIN=$(token_for admin.demo "$PAYFLOW_DEMO_ADMIN_PASSWORD")
M1=$(token_for merchant.demo "$PAYFLOW_DEMO_MERCHANT_PASSWORD")
M2=$(token_for merchant2.demo "$PAYFLOW_DEMO_MERCHANT2_PASSWORD")
[[ -n "$ADMIN" && -n "$M1" && -n "$M2" ]] && pass "three tokens issued" || { fail "token issuance"; exit 1; }

echo "== Merchant onboarding (admin) and profile"
for pair in "Demo Merchant One:$M1" "Demo Merchant Two:$M2"; do
    name="${pair%%:*}"; token="${pair#*:}"
    call POST /api/v1/merchants "$ADMIN" "{\"name\":\"$name\",\"keycloakSubject\":\"$(subject_of "$token")\"}"
    [[ "$STATUS" == 201 || "$STATUS" == 409 ]] && pass "create '$name' (HTTP $STATUS; 409 = already onboarded)" \
        || fail "create '$name' (HTTP $STATUS)"
done
call GET /api/v1/merchants/me "$M1"; expect "merchant.demo GET /merchants/me" 200 "$STATUS"; M1_ID=$(field "$BODY" id)
call GET /api/v1/merchants/me "$M2"; expect "merchant2.demo GET /merchants/me" 200 "$STATUS"; M2_ID=$(field "$BODY" id)
for id in "$M1_ID" "$M2_ID"; do call PATCH "/api/v1/merchants/$id/status" "$ADMIN" '{"status":"ACTIVE"}'; done
call POST /api/v1/merchants "$M1" '{"name":"x","keycloakSubject":"00000000-0000-0000-0000-000000000000"}'
expect "merchant cannot create merchants" 403 "$STATUS"
call GET "/api/v1/merchants?page=0&size=5" "$ADMIN"; expect "admin lists merchants (paginated)" 200 "$STATUS"

echo "== Payments"
PAYMENT_BODY='{"amount":1250.00,"currency":"TRY","paymentMethod":"pm_test_success","description":"smoke"}'
call POST /api/v1/payments "$M1" "$PAYMENT_BODY" "$RUN_ID-pay"
# Since Phase 3 the payment completes asynchronously (ledger saga); the 202 response is always PENDING.
expect "create payment -> 202" 202 "$STATUS"; expect "accepted payment is PENDING in the response" PENDING "$(field "$BODY" status)"
P1=$(field "$BODY" id)
call POST /api/v1/payments "$M1" "$PAYMENT_BODY" "$RUN_ID-pay"
expect "idempotent replay returns same payment" "$P1" "$(field "$BODY" id)"
grep -qi '^Idempotent-Replayed: true' <<<"$HEADERS" && pass "Idempotent-Replayed: true" || fail "replay header"
call POST /api/v1/payments "$M1" '{"amount":1.00,"currency":"TRY","paymentMethod":"pm_test_success"}' "$RUN_ID-pay"
expect "same key, different payload -> 409" 409 "$STATUS"
call POST /api/v1/payments "$M1" '{"amount":10.00,"currency":"TRY","paymentMethod":"pm_test_declined"}' "$RUN_ID-dec"
expect "declined payment -> FAILED" FAILED "$(field "$BODY" status)"; DECLINED_ID=$(field "$BODY" id)
call POST /api/v1/payments "$M1" '{"amount":10.001,"currency":"TRY","paymentMethod":"pm_test_success"}' "$RUN_ID-bad"
expect "invalid amount -> 400" 400 "$STATUS"
call GET "/api/v1/payments/$P1" "$M1"; expect "owner reads payment" 200 "$STATUS"
call GET "/api/v1/payments/$P1" "$M2"; expect "other merchant reads payment -> 404" 404 "$STATUS"
call GET "/api/v1/payments?page=0&size=5" "$M1"; expect "list own payments" 200 "$STATUS"
# Phase 2 refunded a PENDING payment here; since Phase 3 that payment may already be SUCCEEDED, so the
# deterministic non-SUCCEEDED case is the declined payment (refund flows are verified in verify-phase3.sh).
call POST "/api/v1/payments/$DECLINED_ID/refunds" "$M1" "" "$RUN_ID-ref"
expect "refund of FAILED payment -> 409 (only SUCCEEDED is refundable)" 409 "$STATUS"

echo "== Suspension"
call PATCH "/api/v1/merchants/$M2_ID/status" "$ADMIN" '{"status":"SUSPENDED"}'; expect "admin suspends merchant2" 200 "$STATUS"
call POST /api/v1/payments "$M2" "$PAYMENT_BODY" "$RUN_ID-susp"
expect "suspended merchant payment -> 403" 403 "$STATUS"
call PATCH "/api/v1/merchants/$M2_ID/status" "$ADMIN" '{"status":"ACTIVE"}'; expect "admin reactivates merchant2" 200 "$STATUS"

echo "== Ledger (read-only API)"
call GET /api/v1/ledger/balance "$M1"; expect "ledger balance" 200 "$STATUS"; echo "      $BODY"
call GET /api/v1/ledger/entries "$M1"; expect "ledger entries" 200 "$STATUS"

echo "== Exposure"
call GET /internal/v1/merchants/current "$M1"; expect "internal endpoint not routed by gateway" 403 "$STATUS"
call GET /api-docs/payment-service ""; expect "payment OpenAPI document via gateway" 200 "$STATUS"
grep -q '/api/v1/payments' <<<"$BODY" && pass "OpenAPI lists /api/v1/payments" || fail "OpenAPI content"
grep -q '/internal/' <<<"$BODY" && fail "OpenAPI leaks /internal" || pass "OpenAPI hides /internal"

echo "== Merchant Service outage"
docker compose stop merchant-service > /dev/null 2>&1
call POST /api/v1/payments "$M1" '{"amount":5.00,"currency":"TRY","paymentMethod":"pm_test_success"}' "$RUN_ID-outage"
expect "payment while merchant-service down -> 503" 503 "$STATUS"
expect "problem type" "urn:payflow:problem:merchant-service-unavailable" "$(field "$BODY" type)"
call GET /api/v1/ledger/balance "$M1"; expect "ledger while merchant-service down -> 503" 503 "$STATUS"
docker compose start merchant-service > /dev/null 2>&1
echo "      waiting for recovery (Eureka propagation: server response cache + client fetch + LB cache ~30-70 s)..."
# Both discovery paths must see the restarted instance: gateway -> merchant and payment-service -> merchant.
# Otherwise a later run could start inside the propagation window and receive (correct, safe) 503s.
recovered=""
for _ in $(seq 1 36); do
    sleep 5
    call GET /api/v1/merchants/me "$M1"; gateway_path="$STATUS"
    call GET "/api/v1/payments/$P1" "$M1"; payment_path="$STATUS"
    if [[ "$gateway_path" == 200 && "$payment_path" == 200 ]]; then recovered=yes; break; fi
done
[[ -n "$recovered" ]] && pass "gateway and payment-service recovered after merchant-service restart" \
    || fail "recovery (gateway path HTTP $gateway_path, payment path HTTP $payment_path)"
# Confirm stability: several consecutive successful calls on both paths.
stable=yes
for _ in 1 2 3 4 5; do
    call GET /api/v1/merchants/me "$M1"; [[ "$STATUS" == 200 ]] || stable=""
    call GET "/api/v1/payments/$P1" "$M1"; [[ "$STATUS" == 200 ]] || stable=""
    sleep 1
done
[[ -n "$stable" ]] && pass "both paths stable after recovery" || fail "paths not stable after recovery"

echo
if [[ $failures -eq 0 ]]; then echo "All checks passed."; else echo "${failures} check(s) failed."; fi
exit "$failures"
