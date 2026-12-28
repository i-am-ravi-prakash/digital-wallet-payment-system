#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
if [[ ! -e .env ]]; then
  temp=$(mktemp .env.XXXXXXXX)
  for key in POSTGRES_PASSWORD BANK_DB_PASSWORD WALLET_DB_PASSWORD SERVICE_TOKEN JWT_SECRET PIN_PEPPER; do
    echo "$key=$(openssl rand -hex 32)" >> "$temp"
  done
  mv -n "$temp" .env
elif ! grep -q '^PIN_PEPPER=' .env; then
  printf '\nPIN_PEPPER=%s\n' "$(openssl rand -hex 32)" >> .env
fi
