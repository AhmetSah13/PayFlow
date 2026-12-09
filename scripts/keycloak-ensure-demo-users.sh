#!/usr/bin/env bash
# Ensures the synthetic demo users exist in the running "payflow" realm, using Keycloak's admin CLI.
# Needed because --import-realm skips realms that already exist; this keeps existing users and volumes intact.
# Idempotent: existing users are left unchanged.
set -euo pipefail

cd "$(dirname "$0")/.."
set -a
# shellcheck disable=SC1091
source .env
set +a
export MSYS_NO_PATHCONV=1 # keep container paths intact under Git Bash

kcadm() {
    docker compose exec -T keycloak /opt/keycloak/bin/kcadm.sh "$@"
}

kcadm config credentials --server http://localhost:8080 --realm master \
    --user "$KEYCLOAK_ADMIN_USERNAME" --password "$KEYCLOAK_ADMIN_PASSWORD" > /dev/null

ensure_user() {
    local username="$1" password="$2" last_name="$3" role="$4"
    if kcadm get users -r payflow -q "username=${username}" -q exact=true --fields id | grep -q '"id"'; then
        echo "exists:  ${username}"
        return
    fi
    kcadm create users -r payflow -s "username=${username}" -s enabled=true \
        -s "email=${username}@payflow.local" -s emailVerified=true \
        -s firstName=Demo -s "lastName=${last_name}" > /dev/null
    kcadm set-password -r payflow --username "$username" --new-password "$password"
    kcadm add-roles -r payflow --uusername "$username" --rolename "$role"
    echo "created: ${username} (${role})"
}

ensure_user admin.demo "${PAYFLOW_DEMO_ADMIN_PASSWORD}" Admin ADMIN
ensure_user merchant.demo "${PAYFLOW_DEMO_MERCHANT_PASSWORD}" Merchant MERCHANT
ensure_user merchant2.demo "${PAYFLOW_DEMO_MERCHANT2_PASSWORD:?PAYFLOW_DEMO_MERCHANT2_PASSWORD missing in .env}" "Merchant Two" MERCHANT
