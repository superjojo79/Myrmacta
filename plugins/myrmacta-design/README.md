# Plugin `myrmacta-design`

Skills pour **utiliser** Myrmacta (pas pour développer la plateforme) : concevoir chaque concept, bien se servir du serveur MCP, et produire une
**flavor** complète à partir d'une spec métier. Cible : Myrmacta 0.1.x.

| Skill | Rôle |
|---|---|
| `myrmacta-flavor` | englobant : de la spec métier à une flavor livrable |
| `myrmacta-mcp` | bon usage du serveur MCP (modes, dry run, brouillons, secrets) |
| `myrmacta-design-dossier-type` | types de dossier et champs |
| `myrmacta-design-bpmn` | process BPMN et briques |
| `myrmacta-design-dmn` | tables de décision |
| `myrmacta-design-expressions` | expressions JSONata bornées |
| `myrmacta-design-connectors` | connecteurs et contrats http-rest |
| `myrmacta-design-documents` | templates de documents et gabarits de notification |
| `myrmacta-design-organisation` | groupes, ACL, échéances, étapes manuelles |

## Installation

Claude Code : `/plugin marketplace add superjojo79/Myrmacta` puis `/plugin install myrmacta-design@myrmacta`.
Dans ce dépôt, `scripts/vendor-ai-devkit-skills.sh` recopie les mêmes skills vers `.claude/skills` et `.cursor/skills`.

## Garder les skills alignés

- La référence (grammaire, catalogue de briques, guide, manifeste de flavor) est servie par le serveur MCP (resources) : un skill y renvoie.
- `DesignPluginConsistencyTest` casse le build si un skill cite un outil, une resource ou un prompt qui n'existe plus.
- `evals/triggers.json` : demandes types et skill attendu, à rejouer après toute modification d'une description.
- Chaque skill porte une ligne « Cible ». Version du plugin = version de Myrmacta visée (majeure.mineure).
