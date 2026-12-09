#!/bin/bash
# Creates one database and one login role per service (Database per Service).
# Runs only on the first start of an empty data volume.
set -euo pipefail

create_service_database() {
    local database="$1" username="$2" password="$3"
    psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
        -v db="$database" -v usr="$username" -v pwd="$password" <<'EOSQL'
CREATE ROLE :"usr" LOGIN PASSWORD :'pwd';
CREATE DATABASE :"db" OWNER :"usr";
-- Only the owning role may connect: services cannot reach each other's databases.
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
EOSQL
}

create_service_database merchant_db merchant_user "${MERCHANT_DB_PASSWORD:?MERCHANT_DB_PASSWORD is required}"
create_service_database payment_db  payment_user  "${PAYMENT_DB_PASSWORD:?PAYMENT_DB_PASSWORD is required}"
create_service_database ledger_db   ledger_user   "${LEDGER_DB_PASSWORD:?LEDGER_DB_PASSWORD is required}"
create_service_database webhook_db  webhook_user  "${WEBHOOK_DB_PASSWORD:?WEBHOOK_DB_PASSWORD is required}"
create_service_database keycloak_db keycloak_user "${KEYCLOAK_DB_PASSWORD:?KEYCLOAK_DB_PASSWORD is required}"
