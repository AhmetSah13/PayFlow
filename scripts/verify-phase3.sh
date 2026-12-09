#!/usr/bin/env bash
# Phase 3 smoke test against the running Compose stack (through the gateway, real Keycloak tokens, real Kafka).
# Creates new synthetic payments/refunds with fresh idempotency keys (additive only; nothing is deleted and no
# pre-Phase-3 record is replayed). Read-only SQL checks use each service's own database role.
# Fault injection steps (clearly labelled below):
#   * one synthetic authorized payment whose outbox event carries an amount the ledger must reject
#     (demonstrates the full ledger rejection -> compensation flow; no public endpoint can do this);
#   * the Kafka container is stopped and re-created (outbox recovery + persistent broker storage).
# Run verify-phase1.sh and verify-phase2.sh as well for authentication, isolation and rate-limit regression.
set -uo pipefail

cd "$(dirname "$0")/.."
set -a
# shellcheck disable=SC1091
source .env
set +a

GATEWAY="http://localhost:${GATEWAY_HOST_PORT:-8080}"
TOKEN_URL="http://localhost:${KEYCLOAK_HOST_PORT:-8180}/realms/payflow/protocol/openid-connect/token"
RUN_ID="p3-$(date +%s)"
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
subject_of() {
    local payload; payload=$(cut -d. -f2 <<<"$1" | tr '_-' '/+')
    while (( ${#payload} % 4 )); do payload+="="; done
    base64 -d <<<"$payload" 2>/dev/null | sed -n 's/.*"sub":"\([^"]*\)".*/\1/p'
}
call() { # METHOD PATH TOKEN [BODY] [IDEMPOTENCY_KEY] -> STATUS, BODY
    local args=(-s -X "$1" -o /tmp/payflow-body -w '%{http_code}' "${GATEWAY}$2")
    [[ -n "${3:-}" ]] && args+=(-H "Authorization: Bearer $3")
    [[ -n "${4:-}" ]] && args+=(-H "Content-Type: application/json" -d "$4")
    [[ -n "${5:-}" ]] && args+=(-H "Idempotency-Key: $5")
    STATUS=$(curl "${args[@]}")
    BODY=$(cat /tmp/payflow-body)
}
# MSYS_NO_PATHCONV only for docker: Git Bash must not rewrite container paths, but must still translate /tmp
# for curl (which may be the native Windows binary).
dc() { MSYS_NO_PATHCONV=1 docker compose "$@"; }
sql() { # database role query -> unaligned rows (read-only checks; local socket inside the postgres container)
    dc exec -T postgres psql -U "$2" -d "$1" -tAc "$3" | tr -d '\r'
}
# wait_for SECONDS DESCRIPTION COMMAND... : bounded polling, 2 s interval
wait_for() {
    local seconds="$1" description="$2"; shift 2
    local deadline=$((SECONDS + seconds))
    while (( SECONDS < deadline )); do
        if "$@"; then pass "$description"; return 0; fi
        sleep 2
    done
    fail "$description (not reached within ${seconds}s)"; return 1
}
payment_status_is() { call GET "/api/v1/payments/$1" "$M1"; [[ "$(field "$BODY" status)" == "$2" ]]; }
refund_status_is() { call GET "/api/v1/refunds/$1" "$M1"; [[ "$(field "$BODY" status)" == "$2" ]]; }
delivered() { # merchant-token event-id -> delivery SUCCEEDED in history and accepted by the receiver
    [[ -n "$2" ]] || return 1
    call GET "/api/v1/webhooks/deliveries?size=100" "$1"
    grep -q "\"eventId\":\"$2\",[^}]*\"status\":\"SUCCEEDED\"" <<<"$BODY" \
        && dc exec -T webhook-receiver curl -s localhost:9000/events | grep -q "$2"
}
outbox_event_id() { # payment-id event-type
    sql payment_db payment_user "select id from outbox_events where message_key = '$1' and event_type = '$2'"
}
balance() { call GET /api/v1/ledger/balance "$M1"; field "$BODY" merchantPayable; }
add() { awk "BEGIN { printf \"%.2f\", $1 + $2 }"; }

echo "== Stack"
for svc in kafka payment-service ledger-service webhook-service webhook-receiver; do
    state=$(docker compose ps --format '{{.Health}}' "$svc" 2>/dev/null)
    expect "$svc healthy" healthy "$state"
done
TOPICS=$(dc exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list | tr -d '\r')
for topic in payflow.payment-events payflow.ledger-events payflow.payment-events-dlt payflow.ledger-events-dlt; do
    grep -qx "$topic" <<<"$TOPICS" && pass "topic $topic exists" || fail "topic $topic missing"
done

echo "== Tokens and merchants"
refresh_tokens() { # access tokens are short-lived; refreshed before each long section
    ADMIN=$(token_for admin.demo "$PAYFLOW_DEMO_ADMIN_PASSWORD")
    M1=$(token_for merchant.demo "$PAYFLOW_DEMO_MERCHANT_PASSWORD")
    M2=$(token_for merchant2.demo "$PAYFLOW_DEMO_MERCHANT2_PASSWORD")
    [[ -n "$ADMIN" && -n "$M1" && -n "$M2" ]]
}
refresh_tokens && pass "tokens issued" || { fail "token issuance"; exit 1; }
for token in "$M1" "$M2"; do # idempotent onboarding (409 = already onboarded)
    call POST /api/v1/merchants "$ADMIN" "{\"name\":\"Demo Merchant\",\"keycloakSubject\":\"$(subject_of "$token")\"}"
done
call GET /api/v1/merchants/me "$M1"; M1_ID=$(field "$BODY" id)
expect "merchant.demo is ACTIVE" ACTIVE "$(field "$BODY" status)"
BALANCE_BEFORE=$(balance)
echo "      merchant payable balance before: $BALANCE_BEFORE"

echo "== Successful payment saga (PaymentAuthorized -> LedgerPosted -> PaymentSucceeded -> webhook)"
PAYMENT_BODY='{"amount":1250.00,"currency":"TRY","paymentMethod":"pm_test_success","description":"phase3 smoke"}'
call POST /api/v1/payments "$M1" "$PAYMENT_BODY" "$RUN_ID-pay"
expect "create payment -> 202" 202 "$STATUS"; P1=$(field "$BODY" id)
call POST /api/v1/payments "$M1" "$PAYMENT_BODY" "$RUN_ID-pay"; expect "replay #1 returns same payment" "$P1" "$(field "$BODY" id)"
call POST /api/v1/payments "$M1" "$PAYMENT_BODY" "$RUN_ID-pay"; expect "replay #2 returns same payment" "$P1" "$(field "$BODY" id)"
wait_for 60 "payment reaches SUCCEEDED" payment_status_is "$P1" SUCCEEDED
expect "one PAYMENT journal for the payment" 1 \
    "$(sql ledger_db ledger_user "select count(*) from journals where payment_id = '$P1' and journal_type = 'PAYMENT'")"
expect "journal is balanced (debits - credits)" "0.00" "$(sql ledger_db ledger_user "
    select sum(case when e.direction = 'DEBIT' then e.amount else -e.amount end)
    from journal_entries e join journals j on j.id = e.journal_id where j.payment_id = '$P1'")"
expect "entries: clearing 1250.00 / merchant 1225.00 / fee 25.00" "CLEARING:DEBIT:1250.00,MERCHANT_PAYABLE:CREDIT:1225.00,PLATFORM_FEE_REVENUE:CREDIT:25.00" \
    "$(sql ledger_db ledger_user "select string_agg(e.account || ':' || e.direction || ':' || e.amount, ',' order by e.account)
        from journal_entries e join journals j on j.id = e.journal_id where j.payment_id = '$P1'")"
expect "one payment, one idempotency record for the key" "1|1" "$(sql payment_db payment_user "
    select (select count(*) from idempotency_records where idempotency_key = '$RUN_ID-pay'),
           (select count(*) from outbox_events where message_key = '$P1' and event_type = 'PaymentAuthorized')")"
expect "balance +1225.00" "$(add "$BALANCE_BEFORE" 1225)" "$(balance)"
EV_SUCCEEDED=$(outbox_event_id "$P1" PaymentSucceeded)
wait_for 60 "signed PaymentSucceeded webhook delivered and verified by receiver" delivered "$M1" "$EV_SUCCEEDED"

echo "== Declined payment"
refresh_tokens
call POST /api/v1/payments "$M1" '{"amount":10.00,"currency":"TRY","paymentMethod":"pm_test_declined"}' "$RUN_ID-dec"
expect "declined -> FAILED" FAILED "$(field "$BODY" status)"; P_DEC=$(field "$BODY" id)
expect "failure reason" PAYMENT_DECLINED "$(field "$BODY" failureReason)"
EV_DECLINED=$(outbox_event_id "$P_DEC" PaymentFailed)
wait_for 60 "PaymentFailed webhook delivered" delivered "$M1" "$EV_DECLINED"
expect "no journal for declined payment" 0 "$(sql ledger_db ledger_user "select count(*) from journals where payment_id = '$P_DEC'")"

echo "== Full refund (RefundRequested -> reversal journal -> RefundSucceeded -> webhook)"
refresh_tokens
call POST "/api/v1/payments/$P1/refunds" "$M1" "" "$RUN_ID-ref"
expect "refund -> 202" 202 "$STATUS"; R1=$(field "$BODY" id)
call POST "/api/v1/payments/$P1/refunds" "$M1" "" "$RUN_ID-ref2"
expect "second refund with another key -> 409" 409 "$STATUS"
wait_for 60 "refund reaches SUCCEEDED" refund_status_is "$R1" SUCCEEDED
expect "one reversal journal" 1 "$(sql ledger_db ledger_user \
    "select count(*) from journals where payment_id = '$P1' and journal_type = 'REFUND_REVERSAL' and refund_id = '$R1'")"
expect "balance back to the starting value" "$BALANCE_BEFORE" "$(balance)"
EV_REFUND=$(outbox_event_id "$P1" RefundSucceeded)
wait_for 60 "RefundSucceeded webhook delivered" delivered "$M1" "$EV_REFUND"

echo "== Webhook history isolation and receiver signature checks"
refresh_tokens
call GET "/api/v1/webhooks/deliveries?size=100" "$M2"; expect "merchant2 history -> 200" 200 "$STATUS"
if [[ -z "$EV_SUCCEEDED" ]]; then fail "no PaymentSucceeded event id to check isolation with"
elif grep -q "$EV_SUCCEEDED" <<<"$BODY"; then fail "merchant2 sees merchant1 delivery"
else pass "merchant2 cannot see merchant1 deliveries"; fi
call GET "/api/v1/webhooks/deliveries" ""; expect "history without token -> 401" 401 "$STATUS"
receiver_post() { # event-id-header timestamp signature body -> HTTP status from the receiver
    dc exec -T webhook-receiver curl -s -o /dev/null -w '%{http_code}' -X POST localhost:9000/webhooks \
        -H "PayFlow-Event-Id: $1" -H "PayFlow-Timestamp: $2" -H "PayFlow-Signature: $3" --data-binary "$4"
}
sign() { printf '%s' "$1.$2" | openssl dgst -sha256 -hmac "$WEBHOOK_SIGNING_SECRET" | awk '{print "v1=" $NF}'; }
FAKE_ID="00000000-0000-4000-8000-$(date +%s | tail -c 12 | xargs printf '%012d')"
FAKE_BODY="{\"id\":\"$FAKE_ID\",\"type\":\"PaymentSucceeded\"}"
NOW=$(date +%s)
expect "receiver rejects invalid signature" 401 "$(receiver_post "$FAKE_ID" "$NOW" "v1=deadbeef" "$FAKE_BODY")"
expect "receiver rejects tampered body" 401 "$(receiver_post "$FAKE_ID" "$NOW" "$(sign "$NOW" "$FAKE_BODY")" "${FAKE_BODY} ")"
OLD=$((NOW - 3600))
expect "receiver rejects stale timestamp" 401 "$(receiver_post "$FAKE_ID" "$OLD" "$(sign "$OLD" "$FAKE_BODY")" "$FAKE_BODY")"
expect "receiver rejects event id header not matching signed body" 400 \
    "$(receiver_post "11111111-1111-4111-8111-111111111111" "$NOW" "$(sign "$NOW" "$FAKE_BODY")" "$FAKE_BODY")"

echo "== FAULT INJECTION: ledger rejection -> compensation (synthetic payment, merchant.demo)"
refresh_tokens
# Simulates an authorization whose event the ledger must definitively reject (3-decimal amount). The rows are
# inserted exactly as PaymentService would (payment + AUTHORIZED authorization + outbox event in one transaction).
P_REJ=$(sql payment_db payment_user "select gen_random_uuid()"); EV_REJ=$(sql payment_db payment_user "select gen_random_uuid()")
ENVELOPE="{\"eventId\":\"$EV_REJ\",\"eventType\":\"PaymentAuthorized\",\"schemaVersion\":1,\"aggregateId\":\"$P_REJ\",\"merchantId\":\"$M1_ID\",\"correlationId\":\"$P_REJ\",\"occurredAt\":\"$(date -u +%Y-%m-%dT%H:%M:%SZ)\",\"payload\":{\"paymentId\":\"$P_REJ\",\"amount\":1250.005,\"currency\":\"TRY\"}}"
sql payment_db payment_user "begin;
    insert into payments (id, merchant_id, amount, currency, payment_method, description, status, created_at, updated_at, version)
        values ('$P_REJ', '$M1_ID', 1250.00, 'TRY', 'pm_test_success', 'phase3 smoke: injected ledger rejection', 'PENDING', now(), now(), 0);
    insert into simulated_authorizations (id, payment_id, amount, currency, status, created_at, updated_at, version)
        values (gen_random_uuid(), '$P_REJ', 1250.00, 'TRY', 'AUTHORIZED', now(), now(), 0);
    insert into outbox_events (id, topic, message_key, event_type, aggregate_id, payload, created_at)
        values ('$EV_REJ', 'payflow.payment-events', '$P_REJ', 'PaymentAuthorized', '$P_REJ', '$ENVELOPE', now());
    commit;" > /dev/null
wait_for 60 "payment compensated to FAILED" payment_status_is "$P_REJ" FAILED
expect "failure reason" "LEDGER_REJECTED:INVALID_AMOUNT" "$(field "$BODY" failureReason)"
expect "simulated authorization VOIDED" VOIDED \
    "$(sql payment_db payment_user "select status from simulated_authorizations where payment_id = '$P_REJ'")"
expect "no journal for rejected payment" 0 "$(sql ledger_db ledger_user "select count(*) from journals where payment_id = '$P_REJ'")"
wait_for 60 "PaymentFailed webhook for compensated payment delivered" delivered "$M1" "$(outbox_event_id "$P_REJ" PaymentFailed)"

echo "== FAULT INJECTION: Kafka outage -> outbox recovery; broker storage persists across re-creation"
refresh_tokens
dc stop kafka > /dev/null 2>&1
call POST /api/v1/payments "$M1" '{"amount":20.00,"currency":"TRY","paymentMethod":"pm_test_success"}' "$RUN_ID-outage"
expect "payment accepted while Kafka is down" 202 "$STATUS"; P_OUT=$(field "$BODY" id)
sleep 5
expect "event stays unpublished in the outbox" "" \
    "$(sql payment_db payment_user "select published_at from outbox_events where message_key = '$P_OUT'")"
expect "payment still PENDING" PENDING "$(payment_status_is "$P_OUT" PENDING && echo PENDING)"
dc rm -f kafka > /dev/null 2>&1
dc up -d kafka > /dev/null 2>&1
wait_for 120 "re-created Kafka healthy" bash -c '[[ "$(docker compose ps --format "{{.Health}}" kafka)" == healthy ]]'
TOPICS=$(dc exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list | tr -d '\r')
grep -qx payflow.payment-events <<<"$TOPICS" && pass "topics survived container re-creation (kafka-data volume)" \
    || fail "topics lost after re-creation"
wait_for 120 "pending event published and payment SUCCEEDED after recovery" payment_status_is "$P_OUT" SUCCEEDED
expect "single journal after recovery" 1 "$(sql ledger_db ledger_user "select count(*) from journals where payment_id = '$P_OUT'")"

echo "== Pre-Phase-3 records"
LEGACY=$(sql payment_db payment_user "select count(*) from payments p where p.status = 'PENDING'
    and not exists (select 1 from outbox_events o where o.message_key = p.id::text)")
echo "      PENDING payments without outbox events (created before Phase 3, intentionally not replayed): $LEGACY"

echo
if [[ $failures -eq 0 ]]; then echo "All checks passed."; else echo "${failures} check(s) failed."; fi
exit "$failures"
