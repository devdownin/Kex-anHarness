# Guide pédagogique

[`Kex-Agent-Guide-pedagogique.docx`](Kex-Agent-Guide-pedagogique.docx) explique le fonctionnement
de l'agent à un lecteur sans connaissance préalable de l'IA : ses quatre rôles, le trajet d'une
question, le cycle de supervision, les décisions sous autonomie gouvernée, les tâches durables,
la mémoire et les compétences (dont celles que publie Kafka SQL Explorer et leur provenance SIM),
ainsi que l'orchestration multi-agents A2A v1.0.1. Il détaille aussi vingt algorithmes, chacun avec son objectif,
son principe et, le plus souvent, un exemple chiffré, puis les gains et les contraintes (y compris
l'exploitation sur LLM local CPU).

C'est un support de formation. La référence technique reste
[`ARCHITECTURE-LOGICIELLE.md`](../ARCHITECTURE-LOGICIELLE.md) ; l'orchestration multi-agents
A2A v1.0.1 (client/serveur JSON-RPC & SSE, délégations durables, gouvernance et métriques) est
détaillée dans [`A2A-ROADMAP.md`](../A2A-ROADMAP.md), et les garde-fous du harnais ainsi que le
journal d'évolution SIM dans [`HARNESS-CONTEXT.md`](../HARNESS-CONTEXT.md) et
[`harness-sim.json`](../harness-sim.json).

Les seuils et délais cités viennent de [`source/values.json`](source/values.json), où chacun est
rattaché à sa propriété. `scripts/check-guide-values.py`, lancé en CI, échoue dès qu'une valeur
de `application.yml` change sans que `values.json` et le document suivent.

## Régénérer

Playwright et la bibliothèque `docx` sont hors du projet, comme pour les tests navigateur :

```bash
node docs/guide/source/figs.cjs /tmp/guide            # rend les quatre schémas en PNG
node docs/guide/source/build.cjs docs/guide/Kex-Agent-Guide-pedagogique.docx /tmp/guide
```
