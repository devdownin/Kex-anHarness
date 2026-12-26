# Essai de bout en bout du croisement code × cluster

Le job `topology-crosscheck` de `.github/workflows/ci.yml` monte un vrai Kafka 4.4, l'Argos Explorer épinglé (MCP), Argos Architect construit depuis `main` (MCP) et l'agent, puis demande
`kafka_topology_crosscheck` sur le dépôt `shop/` de ce dossier.

Le modèle est simulé (`gateway.py`) : il demande l'outil, puis écrit son résultat dans un fichier. Ce
que l'essai vérifie, c'est donc la chaîne des trois serveurs, pas le choix de l'outil par un modèle —
celui-là est mesuré par `src/test/resources/evals/` (voir `docs/AGENT-EVALUATIONS.md`).

| Fichier | Rôle |
|---|---|
| `shop/` | Trois services : `orders` produit `orders.created` ; `billing` le lit sous le groupe `billing`, produit `invoices.issued` et configure `billing.dlq` ; `notifier` lit les deux sous `notifier` |
| `seed.sh` | Les topics du cluster, des messages dans `orders.created` seulement, `billing` actif, `legacy-reporting` vide et inconnu du code |
| `gateway.py` | Le faux fournisseur compatible OpenAI |
| `check.py` | Les verdicts attendus, et pourquoi chacun |

En local, avec Docker :

```bash
d=src/test/e2e/topology-crosscheck
MYARCHITEC_AUDIT_TARGET=$d/shop docker compose up -d --wait kafka explorer myarchitec-mcp
$d/seed.sh
python3 $d/gateway.py /target /tmp/crosscheck.json      # 4e argument : un dossier d'audit où verser
# l'agent : voir le job topology-crosscheck, puis
python3 $d/check.py /tmp/crosscheck.json
```

Hors conteneur, `shop/` se donne tel quel à Argos Architect : un sous-dossier suivi d'un dépôt git y est
lu seul, au commit du dépôt (Argos Architect 0.9.0). Une version antérieure lisait tout Argos Supervisor à sa place.
