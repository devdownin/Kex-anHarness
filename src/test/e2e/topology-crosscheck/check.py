"""Les verdicts que le croisement doit rendre sur shop/ et le cluster de seed.sh.

Chacun tient une règle du croisement ; le message d'échec la nomme, pour que la CI dise laquelle a
cédé plutôt qu'un écart de JSON.
"""
import json
import sys

result = json.load(open(sys.argv[1], encoding="utf-8"))
failures = []


def expect(ok, rule):
    if not ok:
        failures.append(rule)


if "error" in result:
    print(json.dumps(result, indent=2, ensure_ascii=False))
    sys.exit(f"le croisement n'a pas abouti : {result['error']}")

cluster = result.get("cluster", {})
expect(cluster.get("read") and cluster.get("complete"), "le cluster est lu en entier")
declared = {d["topic"] for d in result.get("declared", [])}
expect({"orders.created", "invoices.issued", "billing.dlq"} <= declared,
       "les topics nommés en clair dans le code sont relevés (dont la DLQ de configuration)")
expect(result.get("declaredNotFound") == [],
       "une DLQ déclarée et présente n'est pas dite absente (Explorer écarte les DLQ par défaut)")

flows = result.get("flows", {})
expect(flows.get("read") is True, "Argos Architect rend les flux par service (kafka_flow_graph)")
rows = {(r["service"], r["role"], r["topic"]): r["verdict"] for r in flows.get("rows", [])}
expected = {
    ("billing", "consomme", "orders.created"): "GROUP_ACTIVE",
    ("notifier", "consomme", "orders.created"): "GROUP_NOT_SEEN",
    ("notifier", "consomme", "invoices.issued"): "GROUP_NOT_SEEN",
    ("billing", "produit", "invoices.issued"): "EMPTY",
    ("orders", "produit", "orders.created"): "HAS_DATA",
}
for key, verdict in expected.items():
    expect(rows.get(key) == verdict, f"{' '.join(key)} → {verdict} (lu : {rows.get(key)})")
undeclared = {(g["topic"], g["group"]) for g in flows.get("undeclaredGroups", [])}
expect(("orders.created", "legacy-reporting") in undeclared,
       "un groupe du cluster que le code ne déclare pas est listé à part")
expect(("orders.created", "billing") not in undeclared, "un groupe déclaré n'est pas « inconnu du code »")

if failures:
    print(json.dumps(result, indent=2, ensure_ascii=False))
    print("\n".join(f"ÉCHEC : {f}" for f in failures), file=sys.stderr)
    sys.exit(1)
print(f"croisement conforme : {len(expected)} verdicts par service, DLQ trouvée, groupe inconnu listé")
