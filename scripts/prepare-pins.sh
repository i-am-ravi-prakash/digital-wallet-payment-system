#!/usr/bin/env bash
# Offline V3 upgrade only. Never print PINs or send them to the database.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
./scripts/setup.sh
out=.local/pin-upgrade
mkdir -p .local
mkdir "$out"
jarfile="$PWD/wallet-service/target/wallet-service-0.1.0.jar"
(cd "$out" && unzip -q "$jarfile" 'BOOT-INF/lib/spring-security-crypto-*.jar' 'BOOT-INF/lib/spring-jcl-*.jar')
cp="$out:$out/BOOT-INF/lib/*"
javac -cp "$cp" -d "$out" wallet-service/src/main/java/com/ravi/wallet/PinCodec.java scripts/PreparePins.java
docker compose exec -T postgres psql -XAt -F $'\t' -v ON_ERROR_STOP=1 -U wallet -d wallet -c \
 "select wallet_id,mobile_number,translate(coalesce(full_name,''),chr(9)||chr(10)||chr(13),'   ') from wallets join users using(user_id) order by wallet_id" |
 java -XX:ActiveProcessorCount=4 -Xmx128m -cp "$cp" com.ravi.wallet.PreparePins "$out"
touch "$out/verified"
