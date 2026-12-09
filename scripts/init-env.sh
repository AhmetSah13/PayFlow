#!/usr/bin/env bash
# Creates a local .env from .env.example, replacing every "change-me" value with a random secret.
# If .env already exists, only appends keys that are missing from it (existing values are never changed).
# Never prints the generated values.
# Usage: bash scripts/init-env.sh [gateway-host-port]
set -euo pipefail

cd "$(dirname "$0")/.."
if [[ ! -f .env.example ]]; then
    echo ".env.example not found." >&2
    exit 1
fi

render_line() {
    local line="$1" gateway_port="$2"
    if [[ -n "$gateway_port" && "$line" == GATEWAY_HOST_PORT=* ]]; then
        echo "GATEWAY_HOST_PORT=${gateway_port}"
    elif [[ "$line" == *=change-me ]]; then
        echo "${line%change-me}$(openssl rand -hex 16)"
    else
        echo "$line"
    fi
}

umask 077
if [[ ! -f .env ]]; then
    while IFS= read -r line || [[ -n "$line" ]]; do
        render_line "${line%$'\r'}" "${1:-}"
    done < .env.example > .env
    echo "Created .env with random development secrets."
    exit 0
fi

added=0
# Make sure appended keys start on a new line.
if [[ -s .env && -n "$(tail -c1 .env)" ]]; then
    echo >> .env
fi
while IFS= read -r line || [[ -n "$line" ]]; do
    line="${line%$'\r'}"
    [[ "$line" =~ ^([A-Z0-9_]+)= ]] || continue
    if ! grep -q "^${BASH_REMATCH[1]}=" .env; then
        render_line "$line" "" >> .env
        echo "Added missing key: ${BASH_REMATCH[1]}"
        added=$((added + 1))
    fi
done < .env.example
echo ".env already existed; ${added} missing key(s) added, existing values unchanged."
