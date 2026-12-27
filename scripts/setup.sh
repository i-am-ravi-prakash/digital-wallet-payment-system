#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
[[ ! -e .env ]] || exit 0
umask 077
temp=$(mktemp .env.XXXXXXXX)
for key in POSTGRES_PASSWORD BANK_DB_PASSWORD WALLET_DB_PASSWORD SERVICE_TOKEN JWT_SECRET; do
  echo "$key=$(openssl rand -hex 32)" >> "$temp"
done
mv -n "$temp" .env
