#!/usr/bin/env bash
# Le cluster que check.py attend : chaque verdict du croisement y a sa raison d'être.
set -euo pipefail
cd "$(dirname "$0")/../../../.."
kx() { docker compose exec -T kafka "$@"; }
bin=/opt/kafka/bin
bs=localhost:9092
for t in orders.created invoices.issued billing.dlq billing.retry; do
  kx $bin/kafka-topics.sh --bootstrap-server $bs --create --if-not-exists --topic "$t" \
    --partitions 1 --replication-factor 1
done
# orders.created a des données ; invoices.issued, que billing produit, reste vide : verdict EMPTY.
for i in 1 2 3 4 5; do echo "{\"orderId\":\"o$i\"}"; done \
  | kx $bin/kafka-console-producer.sh --bootstrap-server $bs --topic orders.created
# legacy-reporting a lu puis s'est arrêté : un groupe vide que le code ne déclare pas.
kx $bin/kafka-console-consumer.sh --bootstrap-server $bs --topic orders.created \
  --group legacy-reporting --from-beginning --max-messages 5 --timeout-ms 20000 > /dev/null
# billing reste connecté pendant tout l'essai : un groupe actif.
docker compose exec -d -T kafka $bin/kafka-console-consumer.sh --bootstrap-server $bs \
  --topic orders.created --group billing --from-beginning
for _ in $(seq 1 30); do
  kx $bin/kafka-consumer-groups.sh --bootstrap-server $bs --describe --group billing --state 2>/dev/null \
    | grep -q Stable && exit 0
  sleep 2
done
echo "le groupe billing n'est jamais devenu actif" >&2
exit 1
