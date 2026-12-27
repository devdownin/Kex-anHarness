# Guide pédagogique

> Fait partie de la [suite Argos](https://devdownin.github.io/Argos/) : [Argos Portal](https://github.com/devdownin/Argos) · [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) · **Argos Supervisor** · [Argos Architect](https://github.com/devdownin/myarchitect) · [Argos RAG](https://github.com/devdownin/SpectraLLM)

[`Kex-Agent-Guide-pedagogique.docx`](Kex-Agent-Guide-pedagogique.docx) explique le fonctionnement
de l'agent à un lecteur sans connaissance préalable de l'IA : ses quatre rôles, le trajet d'une
question (avec routage multi-modèle par tâche, Canary et Shadow Mode A), le cycle de supervision
(en 1 ou 2 temps), les décisions sous autonomie gouvernée, l'assistant Flink SQL gouverné, les tâches durables,
la mémoire (dont bi-temporelle et rappel hybride RRF à 5 canaux), les compétences (dont celles que publie Argos Explorer, `ProbeContract` et leur provenance SIM) et les missions guidées de l'espace `/app`,
la consolidation mémoire gouvernée, ainsi que l'orchestration multi-agents A2A v1.0.1. Il détaille aussi vingt-six algorithmes, chacun avec son objectif,
son principe et, le plus souvent, un exemple chiffré, puis les gains (en distinguant ce qui est garanti par construction, mesuré par banc déterministe ou à mesurer sur modèle réel) et les contraintes (y compris
l'exploitation sur LLM local CPU).

C'est un support de formation. Pour une vue d'ensemble Markdown complète et rigoureuse (comment chaque capacité est utilisée, ce qu'elle apporte et ses limites), lire [`GUIDE-COMPLET-AGENT.md`](../GUIDE-COMPLET-AGENT.md). La référence technique reste
[`ARCHITECTURE-LOGICIELLE.md`](../ARCHITECTURE-LOGICIELLE.md) ; la carte visuelle complète
des outils (quatre familles, parcours gouverné en six étapes et correspondances métier) est
disponible dans [`CARTE-OUTILS.md`](../CARTE-OUTILS.md), l'orchestration multi-agents
A2A v1.0.1 (client/serveur JSON-RPC & SSE, délégations durables, gouvernance et métriques) est
détaillée dans [`A2A-ROADMAP.md`](../A2A-ROADMAP.md), le routeur multi-modèle et le banc local dans
[`MODEL-ROUTING-ROADMAP.md`](../MODEL-ROUTING-ROADMAP.md), les évaluations dans
[`AGENT-EVALUATIONS.md`](../AGENT-EVALUATIONS.md), et les garde-fous du harnais ainsi que le
journal d'évolution SIM dans [`HARNESS-CONTEXT.md`](../HARNESS-CONTEXT.md) et
[`harness-sim.json`](../harness-sim.json).

Le document intègre onze schémas haute densité générés depuis [`source/figs.html`](source/figs.html)
(architecture générale, trajet d'une question, cycle de supervision, arbre de décision N0–N3, carte
des 4 familles d'outils, parcours gouverné d'un appel d'outil, matrice question → outil,
déduplication `--delta` & paliers `CapabilityTier`, mémoire en 4 couches & bi-temporel `asOf`,
rappel hybride RRF à 5 canaux, et consolidation/porte SIM à 5 invariants). Les six schémas de
synthèse sont aussi publiés dans [`docs/images/`](../images/) pour les documents Markdown.

Les seuils et délais cités viennent de [`source/values.json`](source/values.json), où chacun est
rattaché à sa propriété. `scripts/check-guide-values.py`, lancé en CI, échoue dès qu'une valeur
de `application.yml` change sans que `values.json` et le document suivent.

## Régénérer

Playwright et la bibliothèque `docx` sont hors du projet, comme pour les tests navigateur :

```bash
node docs/guide/source/figs.cjs /tmp/guide            # rend les onze schémas en PNG (×2)
python3 docs/guide/source/optimize.py /tmp/guide       # palette de 256 couleurs (Pillow, facultatif)
node docs/guide/source/build.cjs docs/guide/Kex-Agent-Guide-pedagogique.docx /tmp/guide
```
